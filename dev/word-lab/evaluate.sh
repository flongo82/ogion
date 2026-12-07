#!/usr/bin/env bash
# Evaluates Vosk grammars on the recordings, in a Podman container with no network.
# Usage: dev/word-lab/evaluate.sh [--transcribe]
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
IMAGE="localhost/ogion-word-lab:latest"
MODEL="$ROOT/tools/vosk/vosk-model-small-it-0.22"

[[ -d "$MODEL" ]] || "$ROOT/dev/vosk-model.sh"
podman image exists "$IMAGE" || podman build -t "$IMAGE" "$HERE"
podman run --rm --network none \
    -v "$MODEL:/model:ro" \
    -v "$HERE/recordings:/recordings:ro" \
    -v "$ROOT/app/src/main/assets/wakeword/decoys.txt:/decoys.txt:ro" \
    -v "$HERE/evaluate.py:/lab/evaluate.py:ro" \
    "$IMAGE" python3 /lab/evaluate.py "$@"
