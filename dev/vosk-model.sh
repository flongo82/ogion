#!/usr/bin/env bash
# Downloads Vosk's small Italian model (Apache 2.0), checks its MD5 against the official
# list and copies it into the app's assets (outside git). The archive stays in tools/vosk/,
# where the word lab uses it too.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

NAME="vosk-model-small-it-0.22"
MD5="fbd8f9c72cbb8c3dfa3e4581bd3585f4"   # from https://alphacephei.com/vosk/models/model-list.json
DIR="$OGION_ROOT/tools/vosk"
ZIP="$DIR/$NAME.zip"
ASSETS="$OGION_ROOT/app/src/main/assets/vosk-model-it"

mkdir -p "$DIR"
if [[ ! -f "$ZIP" ]]; then
    curl -fL --progress-bar -o "$ZIP.part" "https://alphacephei.com/vosk/models/$NAME.zip"
    mv "$ZIP.part" "$ZIP"
fi
echo "$MD5  $ZIP" | md5sum -c --quiet -

if [[ ! -d "$DIR/$NAME" ]]; then
    TMP="$(mktemp -d "$DIR/extract.XXXXXX")"
    unzip -q "$ZIP" -d "$TMP"
    mv "$TMP/$NAME" "$DIR/$NAME"
    rmdir "$TMP"
fi

rm -rf "$ASSETS"
mkdir -p "$ASSETS"
cp -r "$DIR/$NAME"/{am,conf,graph,ivector} "$ASSETS/"
# Marks the version: the app copies the model into its storage again only when it changes.
echo "$NAME" > "$ASSETS/version"
echo "Model ready: $ASSETS ($(du -sh "$ASSETS" | cut -f1))"
