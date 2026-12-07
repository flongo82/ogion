#!/usr/bin/env bash
# Installs into tools/android-sdk the SDK packages needed to build Ogion.
# Since cmdline-tools 24 the `android` command replaces sdkmanager: Google's terms
# (https://developer.android.com/studio/terms) apply on use, without confirmation, and by
# default it sends usage statistics to Google. Here it is always used with --no-metrics.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

PACKAGES=(
    "platforms;android-37.2" # compileSdk 37.2: Compose 1.13 needs at least 37.1
    "build-tools;36.0.0"     # the minimum for AGP 9.5
)
"$ANDROID_HOME/cmdline-tools/latest/bin/android" --no-metrics --sdk="$ANDROID_HOME" \
    sdk install "${PACKAGES[@]}"
