#!/usr/bin/env bash
# Builds the debug APK, installs it on the adb-connected phone and opens Ogion.
# Installing with -r keeps the app's data.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
cd "$OGION_ROOT"

./gradlew --console=plain :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n io.github.flongo82.ogion/.MainActivity
