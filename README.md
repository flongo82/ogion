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
- **Wake words recognized on the phone.** No audio leaves the phone until it hears one of the two words. It starts from a ready-made open source keyword recognizer (Vosk, with a small Italian model, limited to the two words); then dedicated models (microWakeWord), trained with synthetic voices, more accurate and lighter on the battery.
- **After the word** it records until you stop talking.
- **Sazed:** the voice note (OGG/Opus, the format of Telegram voice notes) is sent from your Telegram account through TDLib, the official library for third-party clients, with your own `api_id` and `api_hash`. You log in yourself in the app; the app can write only to the sazed bot's chat, by a constraint fixed in the code. Sazed does not change: to him it is a voice note like any other. Transcription on the phone is postponed.
- **Bartimaeus:** goes through Home Assistant's Assist pipeline (audio → Whisper → Bartimaeus → Piper), with confirmations that do not require repeating the name. It comes after Bartimaeus's Home Assistant phase.
- **Order:** first the app with sazed, then Bartimaeus.
- **Phone:** Samsung Galaxy S22 Ultra, One UI 8.0, Android 16. The app targets Android 16 (`targetSdk` 36) and installs on Android 10 and later (`minSdk` 29, the first with built-in Opus encoding and OGG files).
- **The words as I say them:** "Bartimeus" is *bar-ti-MÈ-us*; "Sazed" is *sèi-zed*, with a distinct z (as in English, /ˈseɪzɛd/). Vosk's Italian model does not know them: they have to be rebuilt from words it knows, chosen by trying them on my recordings.
- **The sazed bot**: its name and numeric ID, which the app shows at the first login, are fixed in the code.
- **`api_id` and `api_hash` are entered in the app** together with number, code and password: they are neither in the repository nor in the APK.
- **Fixed signing key** in `secrets/`: with the same key, updates keep the app's data, Telegram login included. Android backups of the app's data are disabled.

## Status

First milestone: an APK that listens, recognizes the two words, sends the voice note to sazed and for Bartimaeus shows "Bartimaeus is not connected yet". Stages:

1. Tools and an empty app installed on the phone. *Done on 2026-12-07.*
2. Continuous listening with Vosk and the word lab; alert for Bartimaeus.
3. Recording until the end of speech, and an OGG/Opus voice note.
4. TDLib (built in Podman), Telegram login and sending to the sazed bot.
5. Tests on the phone: battery, reboot, phone calls, no network.

## Development

Kotlin app with Jetpack Compose, Gradle 9.9, Android Gradle Plugin 9.5. From apt you need `openjdk-21-jdk-headless` and `adb`; everything else lives in `tools/` (outside git), and deleting that folder is enough to remove it all.

```bash
dev/sdk.sh       # installs the Android SDK platform and build-tools into tools/
dev/sign.sh      # creates the signing key in secrets/, if missing
dev/connect.sh   # connects adb to the phone over Wi-Fi, finding the port by itself
dev/install.sh   # builds, installs on the phone connected with adb and opens the app
```

The phone is paired only once: Developer options → Wireless debugging → "Pair device with pairing code", then `adb pair IP:PORT CODE` with the values from that window. After that, `dev/connect.sh IP` is enough; it remembers the IP for the next times.

Google's Android SDK is not open source: its terms apply by using it. The `android` command of the cmdline-tools sends usage statistics to Google by default; the scripts always run it with `--no-metrics`.
