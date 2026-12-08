#!/usr/bin/env bash
# Records with the laptop's microphone what can be heard in the room (a show with several
# people talking, on TV or on the radio, a podcast, a conversation), to count in the lab
# how many times Ogion would trigger by mistake. Nobody in the audio must say Ogion's
# names: it is all speech that must not activate it.
#
#   dev/word-lab/record-background.sh [MINUTES]    (30 if you don't say)
#
# Records in 5-minute chunks into recordings/background (outside git); Ctrl+C to stop
# early, the chunk in progress is kept. It can be run again: new chunks add to the old ones.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/recordings/background"
MINUTES="${1:-30}"
[[ "$MINUTES" =~ ^[0-9]+$ && "$MINUTES" -gt 0 ]] || { echo "Usage: $0 [MINUTES]" >&2; exit 1; }
mkdir -p "$DIR"

part=""
finish() {
    if [[ -n "$part" && -s "$part" ]]; then mv "$part" "${part%.part}"; fi
    echo
    echo "Recordings in $DIR"
    exit 0
}
trap finish INT

n=0
left=$((MINUTES * 60))
echo "Recording $MINUTES minutes from the laptop's microphone (Ctrl+C to stop early)."
while ((left > 0)); do
    while [[ -e "$DIR/$(printf '%03d' "$n").wav" ]]; do n=$((n + 1)); done
    secs=$((left < 300 ? left : 300))
    part="$DIR/$(printf '%03d' "$n").wav.part"
    echo "  chunk $(printf '%03d' "$n"): $((secs / 60)) min $((secs % 60)) s"
    arecord -q -f S16_LE -r 16000 -c 1 -d "$secs" "$part" || true
    [[ -s "$part" ]] && mv "$part" "${part%.part}"
    part=""
    left=$((left - secs))
done
finish
