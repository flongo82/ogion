"""Word lab: evaluates the Vosk grammars on the recordings.

Simulates the app: reads the audio in 100 ms chunks and, at each Vosk result, looks for the key
phrases; if it finds one it counts a trigger and starts over. Runs inside the word lab
container (see evaluate.sh), with no network.

You can call in two ways, and Ogion must tell which:
- name and pause (sazed, bartimeus clips): the agent replies by voice, then you speak;
- name and the message right away, in one go (phrases-* clips): Ogion plays a sound and records
  from right after the name.
Traps and speech must not trigger it.

Modes of reading the Vosk results:
- paths (the app's one): a final result that ends with the name is a pause; the name
  followed by other words, or left without a final result for more than CONTINUOUS_S seconds
  after its end, is continuous speech. Vosk closes a final result after 0.5-1 s of silence.
  The phrases in PAUSE_ONLY count only with the pause; in paths-all they always count;
- pause: only the first path;
- partial: the name in any result, even while the phrase goes on;
- final: the name in any final result.

    python3 evaluate.py               compares the alternatives and details the app's one
    python3 evaluate.py --transcribe  shows how the full model transcribes the words on their own

What we learned (2026-12-07, on the first recordings):
- the full model hears "Sazed" as "said", "size", "sede" and "Bartimeus" as
  "bartimeo", "bartimeo s", "bartimeo news";
- with the grammar "phrases + [unk]" alone Vosk slips the key phrases in everywhere: 7-40 false
  alarms in two minutes of reading. The decoy words (assets/wakeword/decoys.txt) bring them to 0-2;
- without decoys the partial results get it wrong much more than the final ones; with the decoys
  they are on par, and respond right after the name instead of at the end of the phrase;
- "said" recovers a few "Sazed" but, read in the middle of phrases, brings false alarms;
- by asking that the name close the phrase (pause mode) the false alarms disappear, "said"
  included; Ogion responds about 0.8 s after the end of the name;
- the full model, without grammar, never gets it wrong but loses a third of the calls;
- the partial results update only every 0.5-1 s: the name said in one go shows up in them
  1-2 s after its end. In the calls with the pause, instead, the final result arrives
  0.7-0.9 s after the name;
- neither the confidence of the words nor a pause before or after the name helps to recognize
  the phrases said in one go (after the name the pause lasts 0.06-0.33 s). When calling with the
  name and waiting for the reply, instead, the pause after the name is always there.
"""

import glob
import json
import os
import sys
import wave
from multiprocessing import Pool

from vosk import KaldiRecognizer, Model, SetLogLevel

MODEL_DIR = "/model"
REC_DIR = "/recordings"
DECOYS_FILE = "/decoys.txt"
RATE = 16000
CHUNK_BYTES = 1600 * 2  # 100 ms of 16-bit samples, as in the app

# The app's configuration (WakeWords.kt) first, then the alternatives.
SAZED_SETS = [["said", "sei zed"], ["sei zed"], ["said"], ["said", "size", "sei zed"]]
BART_SETS = [["bartimeo s", "bartimeo"], ["bartimeo s"], ["bartimeo"]]
MODES = [("paths", True), ("paths-all", True), ("pause", True), ("partial", True)]  # (results, with decoys)
# Key phrases that count only before a pause: "said" spoken in one go fires even while reading.
# In paths-all mode they count in one go too.
PAUSE_ONLY = {"said"}
CONTINUOUS_S = 1.3  # with no final result this long after the name, the speaker is still talking

# Recording category -> expected agent ("S" Sazed, "B" Bartimaeus, None nobody)
# and, in paths mode, the expected path.
EXPECTED = {
    "sazed": "S", "phrases-sazed": "S", "bartimeus": "B", "phrases-bartimeus": "B",
    "traps": None, "speech": None,
}
CALLS = ("sazed", "bartimeus")  # the real calls: the name alone, then a pause
PATH = {"sazed": "pause", "bartimeus": "pause", "phrases-sazed": "continuous", "phrases-bartimeus": "continuous"}

_model = None
_clips = None
_decoys = None


def load_clips():
    clips = []
    for category in EXPECTED:
        for path in sorted(glob.glob(f"{REC_DIR}/{category}/*.wav")):
            with wave.open(path) as w:
                if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, RATE):
                    sys.exit(f"{path}: needs mono WAV, 16 bit, 16 kHz")
                clips.append((category, os.path.basename(path), w.readframes(w.getnframes())))
    return clips


def load_decoys():
    with open(DECOYS_FILE, encoding="utf-8") as f:
        return [line.strip() for line in f if line.strip() and not line.startswith("#")]


def init():
    global _model, _clips, _decoys
    SetLogLevel(-2)  # also the warnings about word alignment
    _model = Model(MODEL_DIR)
    _clips = load_clips()
    _decoys = load_decoys()


def find(tokens, mapping, at_end=False):
    """(agent, index of the last word of the name) of the first key phrase found, or None."""
    for phrase, agent in mapping:
        words = phrase.split()
        starts = [len(tokens) - len(words)] if at_end else range(len(tokens) - len(words) + 1)
        for i in starts:
            if i >= 0 and tokens[i:i + len(words)] == words:
                return agent, i + len(words) - 1
    return None


def detect(text, mapping, at_end=False):
    found = find(text.split(), mapping, at_end)
    return found[0] if found else None


def path_of(result, final, now, mapping, pause_only):
    """In the paths modes: (agent, path, end of the name) if the result calls someone."""
    words = result.get("result") or result.get("partial_result") or []
    tokens = [w["word"] for w in words]
    if final and find(tokens, mapping, at_end=True):
        agent, last = find(tokens, mapping, at_end=True)
        return agent, "pause", words[last]["end"]
    continuous = [(phrase, agent) for phrase, agent in mapping if phrase not in pause_only]
    found = find(tokens, continuous)
    if not found:
        return None
    agent, last = found
    end = words[last]["end"]
    if last == len(tokens) - 1 and not final and now - end < CONTINUOUS_S:
        return None  # maybe they stopped: let's wait for the final result
    return agent, "continuous", end


def triggers(audio, mapping, results, with_decoys):
    """Triggers (second, agent, text, delay) on an audio, as the app would count them.

    The delay is the time between the end of the name and the trigger; None if the audio ends first.
    """
    phrases = sorted({phrase for phrase, _ in mapping})
    decoys = [w for w in _decoys if w not in phrases] if with_decoys else []
    # ensure_ascii=False: Vosk does not decode \u sequences, and would drop the accented words.
    grammar = json.dumps(phrases + decoys + ["[unk]"], ensure_ascii=False)
    rec = KaldiRecognizer(_model, RATE, grammar)
    rec.SetWords(True)
    rec.SetPartialWords(True)
    at_end = results == "pause"
    found = []
    for offset in range(0, len(audio), CHUNK_BYTES):
        final = rec.AcceptWaveform(audio[offset:offset + CHUNK_BYTES])
        if not final and results not in ("partial", "paths"):
            continue
        result = json.loads(rec.Result() if final else rec.PartialResult())
        text = result.get("text", result.get("partial", ""))
        now = (offset + CHUNK_BYTES) / 2 / RATE
        if results.startswith("paths"):
            hit = path_of(result, final, now, mapping, PAUSE_ONLY if results == "paths" else set())
            if hit:
                agent, path, end = hit
                found.append((round(now, 1), agent, f"{text} [{path}]", round(now - end, 2), path))
                rec.Reset()
            continue
        agent = detect(text, mapping, at_end)
        if agent:
            words = result.get("result") or []
            delay = round(now - words[-1]["end"], 2) if final and words else None
            found.append((round(now, 1), agent, text, delay, results))
            rec.Reset()
    result = json.loads(rec.FinalResult())
    end_of_clip = len(audio) / 2 / RATE
    if results.startswith("paths"):
        hit = path_of(result, True, end_of_clip, mapping, PAUSE_ONLY if results == "paths" else set())
        if hit:
            found.append((round(end_of_clip, 1), hit[0], f"{result['text']} [{hit[1]}]", None, hit[1]))
        return found
    agent = detect(result["text"], mapping, at_end)
    if agent:
        found.append((round(end_of_clip, 1), agent, result["text"], None, results))
    return found


def evaluate(job):
    sazed, bart, (results, with_decoys) = job
    # Longer phrases first, as in WakeWords.kt.
    mapping = sorted([(p, "S") for p in sazed] + [(p, "B") for p in bart], key=lambda x: -len(x[0]))
    hits = {c: 0 for c in EXPECTED}
    wrong, false_alarms, missed, wrong_path = [], [], [], []
    delays = {"pause": [], "continuous": []}
    for category, name, audio in _clips:
        found = triggers(audio, mapping, results, with_decoys)
        expected = EXPECTED[category]
        if expected is None:
            hits[category] += len(found)
            false_alarms += [(category, name, t, a, txt) for t, a, txt, _, _ in found]
            continue
        right = [(d, p) for _, a, _, d, p in found if a == expected]
        if right:
            delay, path = right[0]
            if results.startswith("paths") and path != PATH[category]:
                wrong_path.append(f"{category}/{name}")
            else:
                hits[category] += 1
                if delay is not None and path in delays:
                    delays[path].append(delay)
        elif category in CALLS or results.startswith("paths"):
            missed.append(f"{category}/{name}")
        wrong += [(category, name, t, a, txt) for t, a, txt, _, _ in found if a != expected]
    # The calls with the name alone count; in paths mode the phrases in one go too.
    counted = CALLS + (("phrases-sazed", "phrases-bartimeus") if results.startswith("paths") else ())
    calls = sum(hits[c] for c in counted)
    score = calls - 3 * (len(false_alarms) + len(wrong))  # a false alarm weighs more than a missed call
    return score, job, hits, wrong, false_alarms, missed, wrong_path, {k: sorted(v) for k, v in delays.items()}


def transcribe():
    init()
    for category, name, audio in _clips:
        if category not in ("sazed", "bartimeus"):
            continue
        rec = KaldiRecognizer(_model, RATE)
        rec.AcceptWaveform(audio)
        print(f"{category:10} {name}  {json.loads(rec.FinalResult())['text']}")


def main():
    if "--transcribe" in sys.argv:
        return transcribe()
    jobs = [(s, b, m) for m in MODES for s in SAZED_SETS for b in BART_SETS]
    with Pool(min(len(jobs), os.cpu_count()), initializer=init) as pool:
        results = pool.map(evaluate, jobs)
    clips = load_clips()
    counts = {c: sum(1 for cat, _, _ in clips if cat == c) for c in EXPECTED}
    print(f"Clips: {counts}\n")
    print("score = recognized calls - 3 x (false alarms + wrong agent). In paths mode the phrases")
    print("in one go count too, and only if the path is right.\n")
    print("score  sazed  phrS    bart   phrB    wrong   traps  speech   mode       decoys phrases")
    for score, (sazed, bart, (res, dec)), hits, wrong, false_alarms, *_ in sorted(results, key=lambda r: -r[0]):
        c = lambda k: f"{hits[k]:2}/{counts[k]:<2}"
        print(f"{score:5}  {c('sazed')}  {c('phrases-sazed')}  {c('bartimeus')}  {c('phrases-bartimeus')}"
              f"  {len(wrong):6}  {hits['traps']:5}  {hits['speech']:7}  {res:9}  {'yes' if dec else 'no':5}  {sazed} {bart}")
    _, job, _, wrong, false_alarms, missed, wrong_path, delays = results[0]
    print(f"\nThe app's configuration ({job[0]} {job[1]}, mode {job[2][0]}, with decoys):")
    for category, name, t, agent, text in false_alarms + wrong:
        print(f"  false alarm    {category}/{name} at {t}s -> {agent}: «{text}»")
    print(f"  missed         {', '.join(missed) or 'none'}")
    print(f"  wrong path     {', '.join(wrong_path) or 'none'}")
    for path, values in delays.items():
        if values:
            print(f"  {path:13}  responds {values[len(values) // 2]} s after the end of the name"
                  f" (median; from {values[0]} to {values[-1]} s)")


if __name__ == "__main__":
    main()
