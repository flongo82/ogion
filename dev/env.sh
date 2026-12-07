# Ogion's development environment: load it with `source dev/env.sh`.
# Everything that does not come from apt is in tools/ (outside git): deleting it removes it all.
# Exception: adb (from apt) still keeps its keys in ~/.android.

OGION_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export OGION_ROOT
export ANDROID_HOME="$OGION_ROOT/tools/android-sdk"
export ANDROID_USER_HOME="$OGION_ROOT/tools/android-user"
export GRADLE_USER_HOME="$OGION_ROOT/tools/gradle-home"
case ":$PATH:" in
    *":$ANDROID_HOME/cmdline-tools/latest/bin:"*) ;;
    *) export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$PATH" ;;
esac
