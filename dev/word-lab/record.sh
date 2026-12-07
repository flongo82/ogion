#!/usr/bin/env bash
# Records your voice for the word lab, with the laptop's microphone.
# Each clip starts when you press Enter and lasts a few seconds. Recorded clips are skipped:
# you can stop with Ctrl+C and resume. To redo one, delete its file.
# The recordings stay in recordings/ (outside git).
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/recordings"

clip() { # category number seconds text
    local category="$1" n="$2" secs="$3" text="$4"
    local file
    file="$DIR/$category/$(printf '%02d' "$n").wav"
    [[ -f "$file" ]] && return 0
    mkdir -p "$DIR/$category"
    read -rp "  [$n] «$text» — press Enter and speak (${secs} s) " _
    arecord -q -f S16_LE -r 16000 -c 1 -d "$secs" "$file.part"
    mv "$file.part" "$file"
}

phrases() { # category seconds phrase...
    local category="$1" secs="$2" n=0
    shift 2
    for text in "$@"; do
        n=$((n + 1))
        clip "$category" "$n" "$secs" "$text"
    done
}

echo "1/6 — «Sazed» on its own (sèi-zed), 15 times. Vary tone, volume and distance a little."
for i in $(seq 1 15); do clip sazed "$i" 3 "Sazed"; done

echo "2/6 — «Bartimeus» on its own (bar-ti-mè-us), 15 times."
for i in $(seq 1 15); do clip bartimeus "$i" 3 "Bartimeus"; done

echo "3/6 — Phrases that start with Sazed, the way you will really say them."
phrases phrases-sazed 6 \
    "Sazed, ricordami di comprare il pane domani mattina" \
    "Sazed, segna che la riunione è spostata a giovedì" \
    "Sazed, cosa avevo salvato sulle ricette di pesce?" \
    "Sazed, idea per il weekend: una gita sull'Etna" \
    "Sazed, il libro che mi hanno consigliato si chiama Il nome del vento" \
    "Sazed, quanto avevo speso dal meccanico?" \
    "Sazed, nota: chiamare il dentista lunedì" \
    "Sazed, salva questo pensiero per dopo"

echo "4/6 — Phrases that start with Bartimeus."
phrases phrases-bartimeus 6 \
    "Bartimeus, accendi la luce del salotto" \
    "Bartimeus, che temperatura c'è in camera?" \
    "Bartimeus, spegni tutto" \
    "Bartimeus, abbassa le tapparelle" \
    "Bartimeus, la lavatrice ha finito?" \
    "Bartimeus, imposta il riscaldamento a venti gradi"

echo "5/6 — Trap phrases: they sound similar but must not activate anything."
phrases traps 5 \
    "Sei sicuro di voler uscire adesso?" \
    "Sei zero sette quattro" \
    "Sei d'accordo con me?" \
    "Sei sette otto nove" \
    "Mi sei mancato tanto" \
    "Sei stato bravissimo" \
    "Bartolomeo arriva domani" \
    "Al bar ti aspetto alle sei" \
    "Il Timeo di Platone" \
    "Bartali vinse il Giro" \
    "Se sei d'accordo, set e partita" \
    "Ti meritavi di più"

echo "6/6 — Free speech: read aloud any text for two minutes"
echo "      (an article, a book), without saying the two words."
clip speech 1 120 "two minutes of free reading"

echo "Done: recordings in $DIR"
