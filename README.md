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
- **The agents reply aloud, each in their own way.** Sazed, the Terris Keeper from *Mistborn*, is courteous and calm, uses the formal "lei" and talks about his copperminds. Bartimaeus, the djinni of Uruk from Stroud's trilogy, is cheeky and vain and uses the informal "tu"; until he is connected he says so with a quip. Each time a random phrase out of three, in [strings.xml](app/src/main/res/values/strings.xml), with the phone's text-to-speech (Google's, preinstalled, not open source): the same voice for both (it-it-x-itd), Sazed lower and slower, Bartimaeus higher and quicker. While the agent speaks, listening ignores the microphone, and music is turned down: it is best to wait for it to finish before speaking. That is why Sazed, when called with the pause, replies with two words ("Mi dica."): on 2026-12-08 one of his 4-second phrases, silent because the phone was in "Do not disturb", swallowed the whole message. Said in one breath, instead, Sazed only makes a sound; at the end he always confirms with a short phrase ("Lo custodirò.").
- **After a reboot** Android does not let a background app open the microphone: if listening was on, Ogion shows a notification to tap to resume it.
- **Sazed:** the voice note (OGG/Opus, the format of Telegram voice notes) is sent from your Telegram account through TDLib, the official library for third-party clients, with your own `api_id` and `api_hash`. You log in yourself in the app; the app can write only to the sazed bot's chat, by a constraint fixed in the code. Sazed does not change: to him it is a voice note like any other. Transcription on the phone is postponed.
- **Bartimaeus:** goes through Home Assistant's Assist pipeline (audio → Whisper → Bartimaeus → Piper), with confirmations that do not require repeating the name. It comes after Bartimaeus's Home Assistant phase.
- **Order:** first the app with sazed, then Bartimaeus.
- **Phone:** Samsung Galaxy S22 Ultra, One UI 8.0, Android 16. The app targets Android 16 (`targetSdk` 36) and installs on Android 10 and later (`minSdk` 29, the first with built-in Opus encoding and OGG files).
- **The words as I say them:** "Bartimeus" is *bar-ti-MÈ-us*; "Sazed" is *sèi-zed*, with a distinct z (as in English, /ˈseɪzɛd/). Vosk's Italian model does not know them: it rebuilds them from words it knows ("sei zed", "said", "bartimeo"...), chosen by trying them on my recordings.
- **The sazed bot** is in `secrets/sazed-bot.properties`, outside git: the name (without @) and the numeric ID, which the app shows at the first login. The build fixes them in the app; without the file the app looks for no bot and sends nothing.
- **`api_id` and `api_hash` are entered in the app** together with number, code and password: they are neither in the repository nor in the APK. On the phone they are encrypted with an Android Keystore key, like the key that encrypts the TDLib database, where the account login lives.
- **Only allowed requests reach Telegram** ([Guard.kt](app/src/main/kotlin/io/github/flongo82/ogion/telegram/Guard.kt)): login, finding and checking the bot, and sending a voice note to its chat. No texts, forwards, deletions or reads of other conversations.
- **Ogion talks to the agents through a single interface** ([AgentLink.kt](app/src/main/kotlin/io/github/flongo82/ogion/link/AgentLink.kt)): it sends voice or text and gets back a reply (text, later also audio), the ongoing conversation and whether the agent expects a reply. The rest of Ogion does not know who is on the other side. The first adapter, [AssistLink](app/src/main/kotlin/io/github/flongo82/ogion/link/AssistLink.kt), reaches any agent inside Home Assistant with an Assist pipeline over the WebSocket API: Ogion sends the voice while you speak and HA does transcription, agent and reply. Sazed stays on Telegram voice notes for now.
- **Home Assistant with the speaker's token**, never a shared service token: HA decides what that user may control. Address, token, pipeline and language are in `secrets/home-assistant.properties`, outside git; the build fixes them in the APK, which therefore contains the token and must not be given to others. Without the file Bartimaeus shows as not connected.
- **Cleartext traffic only to the phone itself** (`127.0.0.1` and `localhost`, for the development sandbox via `adb reverse`): to any other address the app accepts only encrypted connections.
- **Fixed signing key** in `secrets/`: with the same key, updates keep the app's data, Telegram login included. Android backups of the app's data are disabled.

## Status

First milestone: an APK that listens, recognizes the two words, sends the voice note to sazed and for Bartimaeus shows "Bartimaeus is not connected yet". Stages:

1. Tools and an empty app installed on the phone. *Done on 2026-12-07.*
2. Continuous listening with Vosk and the word lab; alert for Bartimaeus. *Done on 2026-12-07.*
3. Recording until the end of speech, and an OGG/Opus voice note. *Done on 2026-12-07: tried live on both paths, with the screen on and off, on the cable and on battery.* Two paths: if I stop after the name, the agent replies aloud and then listens to me; if I keep talking in one breath, Ogion only makes a short sound and records from right after the name. If I say nothing after the reply, it does not record; before sending, a few seconds to cancel.
4. TDLib (built in Podman), Telegram login and sending to the sazed bot. *Done on 2026-12-08: login from the phone, bot ID fixed, first real voice note sent on its own 10 seconds after the end of the recording. Still to test: the "Send" button on old voice notes and sending without network.* Voice notes recorded since the bot was first verified are sent on their own; earlier ones are sent by hand. The state of each voice note (to send, sent, not sent) shows on the screen.
5. Tests on the phone: battery, reboot, phone calls, no network.
6. Bartimaeus connected to Home Assistant. *In progress: common interface for the agents, adapter for Assist, conversation that continues across turns (5 minutes) and mic reopened when the agent expects a reply, tried out with a fake Home Assistant in the tests.* Still to do: the test from the phone against the sandbox with text and, with Whisper, the one by voice.

## The wake words

Vosk listens with a restricted grammar: the key phrases, 369 decoy words ([decoys.txt](app/src/main/assets/wakeword/decoys.txt)) and `[unk]` for everything else. With the key phrases alone, Vosk squeezes the names into any talk; the decoys give it an alternative, and ordinary speech ends up there.

| I say | Vosk hears | Agent |
|---|---|---|
| Sazed | "sei zed" or "said", then the checks below | Sazed |
| Bartimeus | "bartimeo s" or "bartimeo" | Bartimaeus |

How it tells the two paths apart:

- **Name and pause.** Vosk gives a final result when it hears 0.5-1 seconds of silence: if that result ends with one of the names, I have stopped. The agent replies about 0.8 seconds after the end of the name.
- **In one breath.** The name appears in the partial results followed by other words, or stays the last word for more than 1.3 seconds without the final result arriving. Vosk's partials update only now and then, so the sound comes about 1.5 seconds after the name. The voice note still starts from right after the name: Ogion keeps the last 10 seconds of audio in memory (never saved) and knows from Vosk where the name ends. "said" counts only with the pause: said in one breath it also fired while I was reading a text.
- **The checks after the grammar** ([NameCheck.kt](app/src/main/kotlin/io/github/flongo82/ogion/wakeword/NameCheck.kt)). "Sei" (you are) and "sai" (you know) are said all the time: on 2026-12-07, in a conversation among three or four people and then in front of the TV, the grammar heard "sei zed" or "said" three to six times an hour, always as a name followed by a pause and with maximum confidence; at night it heard names even in almost silent audio. Now a call counts only if:
  - the name is voice (for at least a fifth, measured as for the end of speech), for both agents;
  - for Sazed in one breath, Vosk's full model, without a grammar, listening again to the name (from 0.3 seconds before to 0.2 after) hears it as "said", "size" or "zed": it transcribes the false alarms as they were ("lo stesso", "sei zero sette");
  - for Sazed with the pause, there was at least half a second of silence before the name, or the full model confirms it. From the phone the full model often hears the "Sazed"s said with the pause as "sei" or "sei zero", but whoever calls is usually silent first, while the TV false alarms fell in the middle of speech.

  The full model costs 0.1 to 0.6 seconds on the phone, added to the wait; meanwhile reading from the microphone stops, but the audio is set aside and the voice note loses nothing. Bartimaeus has no full-model check: it has never given false alarms in the middle of speech, and the full model transcribes it in too many different ways.
- **Vosk works only when someone is speaking** ([Doze.kt](app/src/main/kotlin/io/github/flongo82/ogion/listening/Doze.kt)). On 2026-12-08, with the screen off in a quiet house, Vosk was working a quarter of the time and Ogion was using more than half of the battery the phone consumed, about 1.3% an hour (Android's estimate), plus the always-open microphone. Now, when there is no voice for 2 seconds, Vosk stops and closes the phrase in progress. At the first stretch of voice it restarts and listens again to the previous second from the audio memory, because the start of the name could be too weak to count as voice. The volume costs almost nothing. In the word lab it recognizes the same calls as an always-awake Vosk, with no extra false alarms; in the diary the probes say for what share of the time Vosk was awake.

The end of speech is decided by the volume: voice is whatever is more than 2.5 times the background noise, estimated as the minimum of the last 3 seconds.

The phrases, the decoys and the rules were chosen by the word lab: it records my voice, tries the alternatives on the recordings and compares them. On the recordings of 2026-12-07:

- "Bartimeus" alone: 15 calls out of 15, all recognized as a pause;
- "Sazed" alone: 11 out of 15 (two of the missed clips are almost empty), all as a pause;
- phrases in one breath: 11 out of 14 recognized as such, one as a pause (I had stopped after the name);
- two minutes of reading aloud: no false alarms; 12 trap phrases: one, "sei zero sette" heard as "sei zed" in one breath. That is why there is the "Cancel" button;
- with the checks after the grammar: that false alarm and the two from the TV saved by the phone are rejected; the four real calls made to the phone on the evening of 2026-12-07 are recognized (before the silence checks, two were rejected); one word lab call out of 23 is lost, with the name right at the start of the file.

Other things tried and rejected: the full model without a grammar is never wrong but loses a third of the calls; Vosk's confidence does not help tell them apart (the TV false alarms had it at full too). These are only a few minutes of testing: the real false alarms are measured by leaving the phone listening. On 2026-12-07 the conversation gave two in 40 minutes and the TV two in about twenty: hence the second check. For the next ones, the development build saves the audio, and the word lab counts them per hour.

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
dev/test-audio.sh diary                # the test diary, with every call heard
dev/test-audio.sh calls                # copies the audio around each call into the word lab
```

The development build keeps the audio of every call, from 4 seconds before the end of the name to when Ogion replies, so that the word lab can show why it fired. The last 200 calls are kept, in the app's private storage.

Vosk's Italian model (vosk-model-small-it-0.22, open source) is not in git: `dev/vosk-model.sh` downloads it into `tools/vosk`, checks its MD5 and copies the part that is needed into the app's assets. It weighs 88 MB on its own.

TDLib (1.8.71, Boost license, open source) is not in git either: `dev/tdlib.sh` builds it in a rootless Podman container, with the official Android recipe cut down to the phone (arm64-v8a, Android 10 and later), and puts the native library and the Java classes in `app/tdlib`. The first time it downloads about 2 GB and takes about twenty minutes; the archive stays in `tools/tdlib`, and at the end it deletes the build images. With TDLib the development build of the APK weighs about 110 MB.

The sazed bot goes in `secrets/sazed-bot.properties`, outside git; after every change, rebuild:

```properties
username=bot_name
id=0
```

With `id=0` the app, after login, finds the bot by name and shows its ID on the screen, without sending it anything: copy it into the file and rebuild.

Home Assistant goes in `secrets/home-assistant.properties`, outside git; here too, after every change, rebuild:

```properties
url=http://127.0.0.1:8123
token=
pipeline=
language=it
```

`token` is a long-lived access token of the user who speaks (in HA: profile → Security → Long-lived access tokens). `pipeline` is the ID of the agent's Assist pipeline: empty means HA's preferred one, but it is best to always set it (in the sandbox the preferred one is in English). The reply arrives as text and the phone reads it aloud; if the agent has nothing to say, Ogion stays silent after the end-of-phrase sound. `language` is the language in which the phone reads the replies. `127.0.0.1` is the sandbox on the computer, reached from the phone with `adb reverse`; a real Home Assistant needs an `https://` address.

To test Bartimaeus without speaking, with the sandbox running and the phone connected:

```bash
dev/test-ha.sh "accendi la luce della cucina"
```

The bridge between the two 8123 ports (adb reverse) is lost every time adb reconnects to the phone, even if the phone still shows as connected: during voice tests it is best to keep `dev/ha-bridge.sh` running, which checks it every 3 seconds and sets it up again. The test script connects the phone's port 8123 to the computer's, sends the phrase to Ogion as if I had said it and shows the reply and the conversation from the diary; Ogion speaks the reply. A second phrase within 5 minutes continues the same conversation.

The word lab is in `dev/word-lab`:

```bash
dev/word-lab/record.sh     # records my voice with the laptop microphone
dev/word-lab/record-background.sh 30   # 30 minutes of speech from the room (TV, radio, conversations)
dev/word-lab/from-phone.sh             # the latest recording from the phone's Voice Recorder
dev/word-lab/evaluate.sh   # tries the grammars on the recordings
```

The room speech and the false alarms copied from the phone are the hardest tests: nobody calls Ogion in them, and the word lab counts how many false alarms they would give per hour.

The recordings stay in `recordings/`, outside git. The tests run in a rootless Podman container with no network, with Vosk for Python; the image builds itself the first time. `evaluate.sh --transcribe` instead shows how the full model, without a grammar, transcribes the words on their own: for Bartimeus it hears "bartimeo" and "bartimeo s", for Sazed "said", "size" or "sede".

The phone is paired only once: Developer options → Wireless debugging → "Pair device with pairing code", then `adb pair IP:PORT CODE` with the values from that window. After that, `dev/connect.sh IP` is enough; it remembers the IP for the next times.

Google's Android SDK is not open source: its terms apply by using it. The `android` command of the cmdline-tools sends usage statistics to Google by default; the scripts always run it with `--no-metrics`.

## License

Ogion's code is licensed under Apache 2.0 ([LICENSE](LICENSE)). What it uses is open source too: Vosk and its Italian model (Apache 2.0), JNA (Apache 2.0 or LGPL), TDLib (Boost 1.0), the AndroidX and Compose libraries (Apache 2.0). The exceptions are Google's text-to-speech, already on the phone and not included in the app, and the Android SDK, whose terms are Google's.
