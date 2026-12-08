#!/usr/bin/env bash
# Builds TDLib for Android in a rootless Podman container (see dev/tdlib/Containerfile)
# and puts in app/tdlib/ the native library and the Java code the app uses, outside git.
# The built archive stays in tools/tdlib/: if it is already there, the script does not rebuild.
# At the end it deletes the intermediate images of the build (a few GB).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

VERSION="1.8.71-d18edaa"
DIR="$OGION_ROOT/tools/tdlib"
ZIP="$DIR/tdlib-$VERSION.zip"
OUT="$OGION_ROOT/app/tdlib"

mkdir -p "$DIR"
if [[ ! -f "$ZIP" ]]; then
    BASE=docker.io/library/ubuntu:24.04
    podman image exists "$BASE" && HAD_BASE=1 || HAD_BASE=0
    TMP="$(mktemp -d "$DIR/build.XXXXXX")"
    podman build --pull=missing --output "type=local,dest=$TMP" "$OGION_ROOT/dev/tdlib"
    mv "$TMP/tdlib.zip" "$ZIP"
    rmdir "$TMP"
    # Only the images of this build, recognized by their label, and the base image
    # if the build pulled it: the others are not touched.
    podman images -a -q --filter label=ogion=tdlib | sort -u | xargs -r podman rmi -f > /dev/null || true
    [[ $HAD_BASE == 1 ]] || podman rmi "$BASE" > /dev/null || true
fi

TMP="$(mktemp -d "$DIR/extract.XXXXXX")"
unzip -q "$ZIP" 'tdlib/java/*' 'tdlib/libs/*' -d "$TMP"
rm -rf "$OUT"
mv "$TMP/tdlib" "$OUT"
rmdir "$TMP"
echo "TDLib $VERSION in app/tdlib:"
find "$OUT" -type f -printf '  %P (%s bytes)\n'
