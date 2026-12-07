# Ogion

My agents' ear: a personal Android app that is always listening and, when it hears the name of one of the agents, brings it what I say.

In Ursula K. Le Guin's *Earthsea* cycle, Ogion the Silent is the wizard who listens much and speaks little; and in that world whoever speaks someone's true name summons them. Ogion does the same: you say "Bartimeus" or "Sazed", and whoever is called answers.

## The agents

| Word | Agent | What Ogion does |
|---|---|---|
| Bartimeus | Bartimaeus, voice assistant for Home Assistant | Voice conversation through Home Assistant's Assist: transcription, reply read aloud, confirmations |
| Sazed | [sazed](https://github.com/flongo82/sazed-agent), knowledge base in a Telegram chat | Records what you say and sends it as a voice note to the bot's chat, in your name |

## Decisions

- **Native Android app in Kotlin.** It listens with a foreground service: Android shows a persistent notification while the microphone is open.
- **Wake words recognized on the phone.** No audio leaves the phone until it hears one of the two words. It starts from a ready-made open source keyword recognizer (Vosk, with a small Italian model and a restricted grammar: see [The wake words](#the-wake-words)); then dedicated models (microWakeWord), trained with synthetic voices, more accurate and lighter on the battery.
- **Two ways to call.** If I say "Sazed" and stop, the agent replies aloud and then listens to me. If I say "Sazed, ricordami di…" (Sazed, remind me to…) all in one breath, Ogion only makes a short sound and records from right after the name. In both cases it records until I am silent for 2 seconds (2 minutes at most) and at the end the agent confirms aloud with a short phrase ("Lo custodirò."); if after the reply I say nothing for 5 seconds, it gives up and says so. Without text-to-speech, two falling notes or one low note play instead of the phrases.
- **Before sending, 8 seconds to change my mind:** a notification with a "Cancel" button. The voice notes (OGG/Opus, Telegram's format) stay in the app's private storage, the last 20, and on the screen they can be played back and deleted.
- **The agents reply aloud, each in their own way.** Sazed, the Terris Keeper from *Mistborn*, is courteous and calm, uses the formal "lei" and talks about his copperminds. Bartimaeus, the djinni of Uruk from Stroud's trilogy, is cheeky and vain and uses the informal "tu"; until he is connected he says so with a quip. Each time a random phrase out of three, in [strings.xml](app/src/main/res/values/strings.xml), with the phone's text-to-speech (Google's, preinstalled, not open source): the same voice for both (it-it-x-itd), Sazed lower and slower, Bartimaeus higher and quicker. While the agent speaks, listening ignores the microphone, and music is turned down: it is best to wait for it to finish before speaking.
- **After a reboot** Android does not let a background app open the microphone: if listening was on, Ogion shows a notification to tap to resume it.
- **Sazed:** the voice note (OGG/Opus, the format of Telegram voice notes) is sent from your Telegram account through TDLib, the official library for third-party clients, with your own `api_id` and `api_hash`. You log in yourself in the app; the app can write only to the sazed bot's chat, by a constraint fixed in the code. Sazed does not change: to him it is a voice note like any other. Transcription on the phone is postponed.
- **Bartimaeus:** goes through Home Assistant's Assist pipeline (audio → Whisper → Bartimaeus → Piper), with confirmations that do not require repeating the name. It comes after Bartimaeus's Home Assistant phase.
- **Order:** first the app with sazed, then Bartimaeus.
- **Phone:** Samsung Galaxy S22 Ultra, One UI 8.0, Android 16. The app targets Android 16 (`targetSdk` 36) and installs on Android 10 and later (`minSdk` 29, the first with built-in Opus encoding and OGG files).
- **The words as I say them:** "Bartimeus" is *bar-ti-MÈ-us*; "Sazed" is *sèi-zed*, with a distinct z (as in English, /ˈseɪzɛd/). Vosk's Italian model does not know them: it rebuilds them from words it knows ("sei zed", "said", "bartimeo"...), chosen by trying them on my recordings.
- **The sazed bot**: its name and numeric ID, which the app shows at the first login, are fixed in the code.
- **`api_id` and `api_hash` are entered in the app** together with number, code and password: they are neither in the repository nor in the APK.
- **Fixed signing key** in `secrets/`: with the same key, updates keep the app's data, Telegram login included. Android backups of the app's data are disabled.

## Status

First milestone: an APK that listens, recognizes the two words, sends the voice note to sazed and for Bartimaeus shows "Bartimaeus is not connected yet". Stages:

1. Tools and an empty app installed on the phone. *Done on 2026-12-07.*
2. Continuous listening with Vosk and the word lab; alert for Bartimaeus. *Done on 2026-12-07.*
3. Recording until the end of speech, and an OGG/Opus voice note. *Done on 2026-12-07: tried live on both paths, with the screen on and off, on the cable and on battery.* Two paths: if I stop after the name, the agent replies aloud and then listens to me; if I keep talking in one breath, Ogion only makes a short sound and records from right after the name. If I say nothing after the reply, it does not record; before sending, a few seconds to cancel.
4. TDLib (built in Podman), Telegram login and sending to the sazed bot.
5. Tests on the phone: battery, reboot, phone calls, no network.

## The wake words

Vosk listens with a restricted grammar: the key phrases, 369 decoy words ([decoys.txt](app/src/main/assets/wakeword/decoys.txt)) and `[unk]` for everything else. With the key phrases alone, Vosk squeezes the names into any talk; the decoys give it an alternative, and ordinary speech ends up there.

| I say | Vosk hears | Agent |
|---|---|---|
| Sazed | "sei zed" or "said" | Sazed |
| Bartimeus | "bartimeo s" or "bartimeo" | Bartimaeus |

How it tells the two paths apart:

- **Name and pause.** Vosk gives a final result when it hears 0.5-1 seconds of silence: if that result ends with one of the names, I have stopped. The agent replies about 0.8 seconds after the end of the name.
- **In one breath.** The name appears in the partial results followed by other words, or stays the last word for more than 1.3 seconds without the final result arriving. Vosk's partials update only now and then, so the sound comes about 1.5 seconds after the name. The voice note still starts from right after the name: Ogion keeps the last 10 seconds of audio in memory (never saved) and knows from Vosk where the name ends. "said" counts only with the pause: said in one breath it also fired while I was reading a text.

The end of speech is decided by the volume: voice is whatever is more than 2.5 times the background noise, estimated as the minimum of the last 3 seconds.

The phrases, the decoys and the rules were chosen by the word lab: it records my voice, tries the alternatives on the recordings and compares them. On the recordings of 2026-12-07:

- "Bartimeus" alone: 15 calls out of 15, all recognized as a pause;
- "Sazed" alone: 11 out of 15 (two of the missed clips are almost empty), all as a pause;
- phrases in one breath: 11 out of 14 recognized as such, one as a pause (I had stopped after the name);
- two minutes of reading aloud: no false alarms; 12 trap phrases: one, "sei zero sette" heard as "sei zed" in one breath. That is why there is the "Cancel" button.

Other things tried and rejected: the full model without a grammar is never wrong but loses a third of the calls; Vosk's confidence does not help tell them apart. These are only a few minutes of testing: the real false alarms are measured by leaving the phone listening.

## Development

Kotlin app with Jetpack Compose, Gradle 9.9, Android Gradle Plugin 9.5. From apt you need `openjdk-21-jdk-headless` and `adb`; everything else lives in `tools/` (outside git), and deleting that folder is enough to remove it all.

```bash
dev/sdk.sh       # installs the Android SDK platform and build-tools into tools/
dev/sign.sh      # creates the signing key in secrets/, if missing
dev/connect.sh   # connects adb to the phone over Wi-Fi, finding the port by itself
dev/install.sh   # builds, installs on the phone connected with adb and opens the app
```

To test the whole flow on the phone without speaking, the development build can listen to a WAV file (mono, 16-bit, 16 kHz) instead of the microphone. In the final build this door is closed.

```bash
dev/test-audio.sh test.wav             # Ogion listens to the file, then silence
dev/test-audio.sh voice-notes folder/  # copies the recorded voice notes to the laptop
dev/test-audio.sh microphone           # back to the microphone
```

Vosk's Italian model (vosk-model-small-it-0.22, open source) is not in git: `dev/vosk-model.sh` downloads it into `tools/vosk`, checks its MD5 and copies the part that is needed into the app's assets. It weighs 88 MB on its own, and the APK comes to about 95 MB.

The word lab is in `dev/word-lab`:

```bash
dev/word-lab/record.sh     # records my voice with the laptop microphone
dev/word-lab/evaluate.sh   # tries the grammars on the recordings
```

The recordings stay in `recordings/`, outside git. The tests run in a rootless Podman container with no network, with Vosk for Python; the image builds itself the first time. `evaluate.sh --transcribe` instead shows how the full model, without a grammar, transcribes the words on their own: for Bartimeus it hears "bartimeo" and "bartimeo s", for Sazed "said", "size" or "sede".

The phone is paired only once: Developer options → Wireless debugging → "Pair device with pairing code", then `adb pair IP:PORT CODE` with the values from that window. After that, `dev/connect.sh IP` is enough; it remembers the IP for the next times.

Google's Android SDK is not open source: its terms apply by using it. The `android` command of the cmdline-tools sends usage statistics to Google by default; the scripts always run it with `--no-metrics`.
