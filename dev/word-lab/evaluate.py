"""Word lab: evaluates the Vosk grammars on the recordings.

Simulates the app: reads the audio in 100 ms chunks and, at each Vosk result, looks for the key
phrases; if it finds one it counts a trigger and starts over. Runs inside the word lab
container (see evaluate.sh), with no network.

You call the agent with the name alone, Ogion responds and then you speak: the clips with the
name alone (sazed, bartimeus) count as calls. The phrases that start with the name (phrases-*)
only tell if Ogion would respond even to speech in one go; traps and speech must not trigger it.

Modes of reading the Vosk results:
- pause: only final results that end with the name. Vosk closes a final result
  after 0.5-1 s of silence, so the name must be followed by a pause;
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
MODES = [("pause", True), ("partial", True), ("final", True), ("final", False)]  # (results, with decoys)

# Recording category -> expected agent ("S" Sazed, "B" Bartimaeus, None nobody).
EXPECTED = {
    "sazed": "S", "phrases-sazed": "S", "bartimeus": "B", "phrases-bartimeus": "B",
    "traps": None, "speech": None,
}
CALLS = ("sazed", "bartimeus")  # the real calls: the name alone, then a pause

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
    SetLogLevel(-1)
    _model = Model(MODEL_DIR)
    _clips = load_clips()
    _decoys = load_decoys()


def detect(text, mapping, at_end=False):
    tokens = text.split()
    for phrase, agent in mapping:
        words = phrase.split()
        starts = [len(tokens) - len(words)] if at_end else range(len(tokens) - len(words) + 1)
        if any(i >= 0 and tokens[i:i + len(words)] == words for i in starts):
            return agent
    return None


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
    at_end = results == "pause"
    found = []
    for offset in range(0, len(audio), CHUNK_BYTES):
        final = rec.AcceptWaveform(audio[offset:offset + CHUNK_BYTES])
        if not final and results != "partial":
            continue
        result = json.loads(rec.Result() if final else rec.PartialResult())
        text = result.get("text", result.get("partial", ""))
        agent = detect(text, mapping, at_end)
        if agent:
            now = (offset + CHUNK_BYTES) / 2 / RATE
            words = result.get("result") or []
            delay = round(now - words[-1]["end"], 2) if final and words else None
            found.append((round(now, 1), agent, text, delay))
            rec.Reset()
    text = json.loads(rec.FinalResult())["text"]
    agent = detect(text, mapping, at_end)
    if agent:
        found.append((round(len(audio) / 2 / RATE, 1), agent, text, None))
    return found


def evaluate(job):
    sazed, bart, (results, with_decoys) = job
    # Longer phrases first, as in WakeWords.kt.
    mapping = sorted([(p, "S") for p in sazed] + [(p, "B") for p in bart], key=lambda x: -len(x[0]))
    hits = {c: 0 for c in EXPECTED}
    wrong, false_alarms, missed, delays = [], [], [], []
    for category, name, audio in _clips:
        found = triggers(audio, mapping, results, with_decoys)
        expected = EXPECTED[category]
        if expected is None:
            hits[category] += len(found)
            false_alarms += [(category, name, t, a, txt) for t, a, txt, _ in found]
            continue
        right = [d for _, a, _, d in found if a == expected]
        if right:
            hits[category] += 1
            if category in CALLS and right[0] is not None:
                delays.append(right[0])
        elif category in CALLS:
            missed.append(f"{category}/{name}")
        wrong += [(category, name, t, a, txt) for t, a, txt, _ in found if a != expected]
    calls = sum(hits[c] for c in CALLS)
    score = calls - 3 * (len(false_alarms) + len(wrong))  # a false alarm weighs more than a missed call
    return score, job, hits, wrong, false_alarms, missed, sorted(delays)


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
    print("score = calls (name alone) - 3 x (false alarms + wrong agent)\n")
    print("score  sazed  phrS    bart   phrB    wrong   traps  speech   mode       decoys phrases")
    for score, (sazed, bart, (res, dec)), hits, wrong, false_alarms, _, _ in sorted(results, key=lambda r: -r[0]):
        c = lambda k: f"{hits[k]:2}/{counts[k]:<2}"
        print(f"{score:5}  {c('sazed')}  {c('phrases-sazed')}  {c('bartimeus')}  {c('phrases-bartimeus')}"
              f"  {len(wrong):6}  {hits['traps']:5}  {hits['speech']:7}  {res:9}  {'yes' if dec else 'no':5}  {sazed} {bart}")
    _, job, _, wrong, false_alarms, missed, delays = results[0]
    print(f"\nThe app's configuration ({job[0]} {job[1]}, mode {job[2][0]}, with decoys):")
    for category, name, t, agent, text in false_alarms + wrong:
        print(f"  false alarm    {category}/{name} at {t}s -> {agent}: «{text}»")
    print(f"  missed         {', '.join(missed) or 'none'}")
    if delays:
        print(f"  responds after {delays[len(delays) // 2]} s from the end of the name (median; from {delays[0]} to {delays[-1]} s)")


if __name__ == "__main__":
    main()
