"""Word lab: evaluates the Vosk grammars on the recordings.

Simulates the app: reads the audio in 100 ms chunks and, at each Vosk result, looks for the key
phrases; if it finds one it counts a trigger and starts over. Runs inside the word lab
container (see evaluate.sh), with no network.

You can call in two ways, and Ogion must tell which:
- name and pause (sazed, bartimeus clips): the agent replies by voice, then you speak;
- name and the message right away, in one go (phrases-* clips): Ogion plays a sound and records
  from right after the name.
Traps and speech must not trigger it, nor must background (record-background.sh: TV, radio,
conversations) or alarms (the audio of the false alarms on the phone, from test-audio.sh calls):
for these the lab counts the false alarms per hour.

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

Then, from the phone (2026-12-07, evening):
- in a conversation among three or four people and in front of the TV the grammar heard
  Sazed three to six times an hour: always with the pause, "said" or "sei zed", confidence 1.0;
- the full model, hearing again only the audio around the name, transcribes the real name "said"
  or "size" and the false alarms as they were ("lo stesso", "sei", "sei zero sette"). As a second
  check it rejects all the known false alarms and loses one real call out of 17, with any
  window between 0.3/0.2 and 1.2/0.5 seconds; the app uses the shortest, the fastest.

And for the battery (2026-12-08): Vosk can sleep when nobody speaks. Waking up at the first
voice frame with 1 second of replay, and falling asleep again after 2 seconds without voice,
it recognizes the same calls as an always-awake Vosk, with no extra false alarms; with 1.5 seconds
of replay it loses a phrase in one go, with 1 second of waiting it loses calls and makes mistakes.
"""

import array
import glob
import json
import math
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
# Minimum confidence of the words of the name, tried only on the app's configuration.
MIN_CONFS = [0.7, 0.8, 0.9, 0.95]
# Second check (WakeWords.kt): the audio around the name, heard again by the full model without
# grammar, must contain one of these words. Windows (seconds before the start of the name,
# after the end) tried on the app's configuration; the first one is the app's.
CONFIRM = {"S": {"said", "size", "zed"},
           "B": {"bartimeo", "news", "mews", "meu", "us", "mans", "times", "mouse", "tmnews", "martin",
                 "marti", "myers"}}
# With the pause, after a silence, less is enough (NameCheck.kt): for Sazed also "sei".
CONFIRM_AFTER_SILENCE = {"S": CONFIRM["S"] | {"sei"}}
CONFIRM_WINDOWS = [(0.3, 0.2), (0.5, 0.3), (0.8, 0.5), (1.2, 0.5)]
# The other checks of NameCheck.kt, with the same voice measure as SpeechGate.kt: the name
# must be voice for at least MIN_VOICE_FRACTION; with the pause, if there is silence before the
# name, the confirmation uses CONFIRM_AFTER_SILENCE.
MIN_VOICE_FRACTION = 0.2
SILENCE_BEFORE_S = 0.5
ATTACHED_MAX_S = 0.5
NAME_MAX_S = 1.5
# Key phrases that count only before a pause: "said" spoken in one go fires even while reading.
# In paths-all mode they count in one go too.
# Intermittent Vosk: it sleeps when nobody speaks (SpeechGate hears no voice) and wakes up at the
# first voice frame, replaying from the audio memory PRE_ROLL seconds back. It falls asleep again
# after HANGOVER seconds without voice, closing the phrase in progress. (pre-roll, hangover) in seconds.
DOZES = [(1.0, 2.0), (0.5, 2.0), (1.5, 2.0), (1.0, 1.0), (1.0, 3.0)]

PAUSE_ONLY = {"said"}
CONTINUOUS_S = 1.3  # with no final result this long after the name, the speaker is still talking

# Recording category -> expected agent ("S" Sazed, "B" Bartimaeus, None nobody)
# and, in paths mode, the expected path.
EXPECTED = {
    "sazed": "S", "phrases-sazed": "S", "bartimeus": "B", "phrases-bartimeus": "B",
    # Real calls from the phone (test-audio.sh calls), already sorted.
    "phone-sazed": "S", "phone-phrases-sazed": "S", "phone-bartimeus": "B",
    "traps": None, "speech": None, "background": None, "alarms": None,
}
NEGATIVE = [c for c, agent in EXPECTED.items() if agent is None]
CALLS = ("sazed", "bartimeus", "phone-sazed", "phone-bartimeus")  # the name alone, then a pause
PATH = {"sazed": "pause", "bartimeus": "pause", "phrases-sazed": "continuous", "phrases-bartimeus": "continuous",
        "phone-sazed": "pause", "phone-bartimeus": "pause", "phone-phrases-sazed": "continuous"}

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
    """(agent, indices of the first and of the last word of the name) of the first key phrase, or None."""
    for phrase, agent in mapping:
        words = phrase.split()
        starts = [len(tokens) - len(words)] if at_end else range(len(tokens) - len(words) + 1)
        for i in starts:
            if i >= 0 and tokens[i:i + len(words)] == words:
                return agent, i, i + len(words) - 1
    return None


def confident(words, first, last, min_conf):
    """Is Vosk sure enough of the name? The final "s" of "bartimeo s" does not count."""
    confs = [w.get("conf", 1.0) for w in words[first:last + 1] if w["word"] != "s"]
    return not confs or min(confs) >= min_conf


def detect(text, mapping, at_end=False):
    found = find(text.split(), mapping, at_end)
    return found[0] if found else None


def path_of(result, final, now, mapping, pause_only, min_conf=0.0):
    """In the paths modes: (agent, path, end and start of the name) if the result calls someone."""
    words = result.get("result") or result.get("partial_result") or []
    tokens = [w["word"] for w in words]
    found = find(tokens, mapping, at_end=True) if final else None
    if found:
        agent, first, last = found
        return (agent, "pause", words[last]["end"], words[first]["start"]) if confident(words, first, last, min_conf) else None
    continuous = [(phrase, agent) for phrase, agent in mapping if phrase not in pause_only]
    found = find(tokens, continuous)
    if not found:
        return None
    agent, first, last = found
    if not confident(words, first, last, min_conf):
        return None
    end = words[last]["end"]
    if last == len(tokens) - 1 and not final and now - end < CONTINUOUS_S:
        return None  # maybe they stopped: let's wait for the final result
    return agent, "continuous", end, words[first]["start"]


def frame_levels(audio):
    """The volume (RMS) of each 20 ms frame, like SpeechGate."""
    samples = array.array("h")
    samples.frombytes(audio)
    return [math.sqrt(sum(x * x for x in samples[i:i + 320]) / 320) for i in range(0, len(samples) - 319, 320)]


class Gate:
    """SpeechGate.kt: a 20 ms frame is voice above 2.5 times the background noise (at least 150).

    The background noise is the minimum of the average volume in 60 ms blocks over the last 3 seconds.
    """

    def __init__(self):
        self.blocks, self.total, self.frames, self.floor = [], 0.0, 0, 150 / 2.5

    def accept(self, levels):
        speech = []
        for level in levels:
            self.total, self.frames = self.total + level, self.frames + 1
            if self.frames == 3:
                self.blocks = (self.blocks + [self.total / 3])[-50:]
                self.total, self.frames, self.floor = 0.0, 0, min(self.blocks)
            speech.append(level > max(self.floor * 2.5, 150))
        return speech


def voice_frames(levels, at):
    """Which frames are voice, with the background noise of the 3 seconds before frame [at]."""
    blocks = [sum(levels[i:i + 3]) / 3 for i in range(max(0, at - 150), at - 2, 3)]
    threshold = max(2.5 * min(blocks), 150) if blocks else 150
    return [level > threshold for level in levels]


def accepted(audio, levels, agent, path, start, end, now, window):
    """The app's checks after the grammar (NameCheck.kt). Without [window], no check."""
    if not window:
        return True
    last = min(int(end * 50), len(levels))
    first = min(max(int(start * 50), last - int(NAME_MAX_S * 50), 0), last)
    voice = voice_frames(levels, first)
    if sum(voice[first:last]) < MIN_VOICE_FRACTION * max(1, last - first):
        return False
    if agent not in CONFIRM:
        return True
    k, attached = first - 1, 0
    while k >= 0 and attached < ATTACHED_MAX_S * 50 and voice[k]:
        attached, k = attached + 1, k - 1
    silent = 0
    while k >= 0 and not voice[k]:
        silent, k = silent + 1, k - 1
    after_silence = path == "pause" and silent / 50 >= SILENCE_BEFORE_S
    return confirmed(audio, agent, start, end, now, window, after_silence)


def confirmed(audio, agent, start, end, now, window, after_silence=False):
    """The app's second check: does the full model confirm the name?"""
    before, after = window
    start = max(start, end - NAME_MAX_S) - before
    stop = min(end + after, now)  # the app only has the audio that arrived up to the moment of the call
    rec = KaldiRecognizer(_model, RATE)
    rec.AcceptWaveform(audio[max(0, int(start * RATE)) * 2:int(stop * RATE) * 2])
    accepted = CONFIRM_AFTER_SILENCE.get(agent, CONFIRM[agent]) if after_silence else CONFIRM[agent]
    return any(w in accepted for w in json.loads(rec.FinalResult())["text"].split())


def triggers(audio, mapping, results, with_decoys, min_conf=0.0, window=None, doze=None, stats=None):
    """Triggers (second, agent, text, delay) on an audio, as the app would count them.

    The delay is the time between the end of the name and the trigger; None if the audio ends first.
    With [doze] (pre-roll, hangover) Vosk works intermittently, as in the app (Doze.kt): before
    the clip the room was silent, so Vosk starts asleep. In [stats] it adds up the
    samples given to Vosk and those in all.
    """
    if doze:
        return dozing_triggers(audio, mapping, with_decoys, window, doze, stats)
    levels = frame_levels(audio) if window else None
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
            hit = path_of(result, final, now, mapping, PAUSE_ONLY if results == "paths" else set(), min_conf)
            if hit:
                agent, path, end, start = hit
                if accepted(audio, levels, agent, path, start, end, now, window):
                    found.append((round(now, 1), agent, f"{text} [{path}]", round(now - end, 2), path))
                rec.Reset()  # like the app: Vosk starts over even if the check rejects the name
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
        hit = path_of(result, True, end_of_clip, mapping, PAUSE_ONLY if results == "paths" else set(), min_conf)
        if hit and accepted(audio, levels, hit[0], hit[1], hit[3], hit[2], end_of_clip, window):
            found.append((round(end_of_clip, 1), hit[0], f"{result['text']} [{hit[1]}]", None, hit[1]))
        return found
    agent = detect(result["text"], mapping, at_end)
    if agent:
        found.append((round(end_of_clip, 1), agent, result["text"], None, results))
    return found


def dozing_triggers(audio, mapping, with_decoys, window, doze, stats):
    """Like triggers in paths mode, but with Vosk sleeping when nobody speaks."""
    pre_roll, hangover = int(doze[0] * RATE), int(doze[1] * RATE)
    levels = frame_levels(audio)
    gate = Gate()
    phrases = sorted({phrase for phrase, _ in mapping})
    decoys = [w for w in _decoys if w not in phrases] if with_decoys else []
    rec = KaldiRecognizer(_model, RATE, json.dumps(phrases + decoys + ["[unk]"], ensure_ascii=False))
    rec.SetWords(True)
    rec.SetPartialWords(True)
    found = []
    awake, quiet, asleep_for, fed, skipped = False, 0, 0, 0, 0

    def check(result, final, now):
        # Vosk's times count only the audio it received: for the clip, the skipped samples are added.
        hit = path_of(result, final, fed / RATE, mapping, PAUSE_ONLY)
        if not hit:
            return False
        agent, path, end, start = hit
        end, start = end + skipped / RATE, start + skipped / RATE
        if accepted(audio, levels, agent, path, start, end, now, window):
            text = result.get("text", result.get("partial", ""))
            found.append((round(now, 1), agent, f"{text} [{path}]", round(now - end, 2), path))
        return True

    for offset in range(0, len(audio), CHUNK_BYTES):
        pos, count = offset // 2, len(audio[offset:offset + CHUNK_BYTES]) // 2
        now = (pos + count) / RATE
        voice = any(gate.accept(levels[pos // 320:(pos + count) // 320]))
        if voice:
            quiet = 0
            start = pos
            if not awake:
                back = min(pre_roll, asleep_for)
                skipped -= back
                start = pos - back
                awake = True
                rec.Reset()
        elif not awake:
            skipped += count
            asleep_for += count
            continue
        else:
            quiet += count
            if quiet >= hangover:
                # Falls asleep again: closes the phrase in progress, which might end with the name.
                check(json.loads(rec.FinalResult()), True, pos / RATE)
                awake, asleep_for = False, count
                skipped += count
                continue
            start = pos
        chunk = audio[start * 2:(pos + count) * 2]
        final = rec.AcceptWaveform(chunk)
        fed += len(chunk) // 2
        if check(json.loads(rec.Result() if final else rec.PartialResult()), final, now):
            rec.Reset()
    if awake:
        check(json.loads(rec.FinalResult()), True, len(audio) / 2 / RATE)
    if stats is not None:
        stats[0] += fed
        stats[1] += len(audio) // 2
    return found


def evaluate(job):
    sazed, bart, (results, with_decoys, min_conf, window, doze) = job
    # Longer phrases first, as in WakeWords.kt.
    mapping = sorted([(p, "S") for p in sazed] + [(p, "B") for p in bart], key=lambda x: -len(x[0]))
    hits = {c: 0 for c in EXPECTED}
    wrong, false_alarms, missed, wrong_path = [], [], [], []
    delays = {"pause": [], "continuous": []}
    awake = {"calls": [0, 0], "no": [0, 0]}  # samples given to Vosk, samples in all
    for category, name, audio in _clips:
        stats = awake["no" if EXPECTED[category] is None else "calls"]
        found = triggers(audio, mapping, results, with_decoys, min_conf, window, doze, stats)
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
    counted = CALLS + (("phrases-sazed", "phrases-bartimeus", "phone-phrases-sazed") if results.startswith("paths") else ())
    calls = sum(hits[c] for c in counted)
    score = calls - 3 * (len(false_alarms) + len(wrong))  # a false alarm weighs more than a missed call
    awake = {k: (fed / total if total else 0) for k, (fed, total) in awake.items()}
    return score, job, hits, wrong, false_alarms, missed, wrong_path, {k: sorted(v) for k, v in delays.items()}, awake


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
    app = (SAZED_SETS[0], BART_SETS[0])
    jobs = [app + (("paths", True, 0.0, CONFIRM_WINDOWS[0], DOZES[0]),)]  # the app, first
    jobs += [app + (("paths", True, 0.0, CONFIRM_WINDOWS[0], None),)]  # the app with Vosk always awake
    jobs += [app + (("paths", True, 0.0, CONFIRM_WINDOWS[0], d),) for d in DOZES[1:]]
    jobs += [(s, b, (res, dec, 0.0, None, None)) for res, dec in MODES for s in SAZED_SETS for b in BART_SETS]
    jobs += [app + (("paths", True, c, None, None),) for c in MIN_CONFS]
    jobs += [app + (("paths", True, 0.0, w, None),) for w in CONFIRM_WINDOWS[1:]]
    with Pool(min(len(jobs), os.cpu_count()), initializer=init) as pool:
        results = pool.map(evaluate, jobs)
    clips = load_clips()
    counts = {c: sum(1 for cat, _, _ in clips if cat == c) for c in EXPECTED}
    negative_hours = sum(len(audio) for cat, _, audio in clips if cat in NEGATIVE) / 2 / RATE / 3600
    print(f"Clips: {counts}")
    print(f"Speech that must not trigger anything: {negative_hours * 60:.1f} minutes\n")
    print("score = recognized calls - 3 x (false alarms + wrong agent). In paths mode the phrases")
    print("in one go count too, and only if the path is right.\n")
    print("false/hour = false alarms (and wrong agents) per hour of speech that must not trigger anything.\n")
    print("check = seconds before and after the name heard again by the full model (- without second check).\n")
    print("phoneS, phoneC, phoneB: real calls from the phone (Sazed with the pause, Sazed in one go, Bartimeus).\n")
    print("doze = intermittent Vosk (pre-roll/hangover in seconds; - always awake); awake = how much")
    print("of the audio Vosk listens to, in the clips with the calls and in those without.\n")
    print("score  sazed  phrS    bart   phrB    phoneS phoneC phoneB wrong   traps  speech   backgr   alarms   false/hour mode       decoys conf  check     doze     awake    phrases")
    for score, (sazed, bart, (res, dec, conf, window, doze)), hits, wrong, false_alarms, *_, awake in sorted(results, key=lambda r: -r[0]):
        c = lambda k: f"{hits[k]:2}/{counts[k]:<2}"
        per_hour = (len(false_alarms) + len(wrong)) / negative_hours if negative_hours else 0
        print(f"{score:5}  {c('sazed')}  {c('phrases-sazed')}  {c('bartimeus')}  {c('phrases-bartimeus')}"
              f"  {c('phone-sazed')}  {c('phone-phrases-sazed')}  {c('phone-bartimeus')}"
              f"  {len(wrong):6}  {hits['traps']:5}  {hits['speech']:7}  {hits['background']:7}  {hits['alarms']:7}"
              f"  {per_hour:9.0f}  {res:9}  {'yes' if dec else 'no':5}  {conf:4}  {'-' if not window else '%g/%g' % window:8}"
              f"  {'-' if not doze else '%g/%g' % doze:7}  {'-' if not doze else '%d/%d%%' % (100 * awake['calls'], 100 * awake['no']):7}  {sazed} {bart}")
    _, job, _, wrong, false_alarms, missed, wrong_path, delays, _ = results[0]
    print(f"\nThe app's configuration ({job[0]} {job[1]}, mode {job[2][0]}, with decoys, check {job[2][3]}, doze {job[2][4]}):")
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
