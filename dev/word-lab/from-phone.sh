#!/usr/bin/env bash
# Brings into the lab a recording made with the phone's Voice Recorder (Samsung): it
# copies it with adb and converts it to mono, 16-bit, 16 kHz WAV in recordings/background, the
# speech in which nobody calls Ogion. It copies only the recordings you name, never the others.
#
#   dev/word-lab/from-phone.sh            the latest recording
#   dev/word-lab/from-phone.sh --list     the recordings on the phone
#   dev/word-lab/from-phone.sh "NAME.m4a" ...   the ones with these names
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/../env.sh"
DIR="$OGION_ROOT/dev/word-lab/recordings/background"

# Where Voice Recorder saves, depending on the One UI version.
SRC=""
for candidate in "/sdcard/Recordings/Voice Recorder" "/sdcard/Voice Recorder"; do
    if adb shell "[ -d '$candidate' ]"; then SRC="$candidate"; break; fi
done
[[ -n "$SRC" ]] || { echo "Cannot find the Voice Recorder folder on the phone." >&2; exit 1; }

recordings() { adb shell "ls -1t '$SRC'" | tr -d '\r' | grep -iE '\.(m4a|3gp|amr|wav|mp3)$' || true; }

if [[ "${1:-}" == "--list" ]]; then
    recordings
    exit 0
fi
if (($# == 0)); then
    newest="$(recordings | head -n 1)"
    [[ -n "$newest" ]] || { echo "No recordings in $SRC." >&2; exit 1; }
    set -- "$newest"
fi

mkdir -p "$DIR"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
for name in "$@"; do
    out="$DIR/phone-${name%.*}.wav"
    out="${out// /-}"
    if [[ -f "$out" ]]; then echo "Already in the lab: $out"; continue; fi
    adb pull "$SRC/$name" "$TMP/original" > /dev/null
    ffmpeg -nostdin -loglevel error -i "$TMP/original" -ac 1 -ar 16000 -c:a pcm_s16le "$out.part.wav"
    mv "$out.part.wav" "$out"
    minutes="$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$out" | awk '{printf "%.1f", $1 / 60}')"
    echo "$out ($minutes minutes)"
done
