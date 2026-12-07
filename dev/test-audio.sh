#!/usr/bin/env bash
# Development only: makes Ogion, on the phone, listen to a WAV file instead of the microphone,
# to test the whole path (call, reply, recording, voice note) without speaking.
# The WAV must be mono, 16-bit, 16 kHz; after the end of the file Ogion hears silence.
#
#   dev/test-audio.sh file.wav          listens to the file
#   dev/test-audio.sh microphone        goes back to the microphone
#   dev/test-audio.sh voice-notes DIR   copies the recorded voice notes into DIR
#   dev/test-audio.sh diary             shows the test diary (newest lines at the bottom)
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
PKG=io.github.flongo82.ogion

case "${1:-}" in
    "") sed -n '2,10p' "${BASH_SOURCE[0]}"; exit 1 ;;
    diary)
        adb exec-out run-as "$PKG" sh -c 'cat files/diary.1.txt files/diary.txt 2>/dev/null'
        exit 0 ;;
    microphone) name=microphone ;;
    voice-notes)
        dir="${2:?missing the folder}"
        mkdir -p "$dir"
        for f in $(adb shell run-as "$PKG" ls files/voice-notes | tr -d '\r'); do
            adb exec-out run-as "$PKG" cat "files/voice-notes/$f" > "$dir/$f"
            echo "$dir/$f"
        done
        exit 0 ;;
    *)
        name="$(basename "$1")"
        adb exec-in run-as "$PKG" sh -c "mkdir -p files/test-audio && cat > files/test-audio/$name" < "$1" ;;
esac
adb shell am start -n "$PKG/.MainActivity" --es test_audio "$name" > /dev/null
echo "Ogion is listening to: $name"
