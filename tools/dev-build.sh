#!/bin/zsh
# Local build helper for the WiFiTester workspace.
#
#   ./tools/dev-build.sh                  -> unit tests + debug APK
#   ./tools/dev-build.sh assembleDebug    -> any gradle task passthrough
#
# The toolchain lives under ~/.ac-toolchain (jdk-17, gradle 8.14.5,
# android-sdk). The old /tmp/opencode packs were wiped by a reboot; this
# script now points only at the persistent toolchain. Note: when running
# from inside the DSH sandbox, tests additionally need
# GRADLE_USER_HOME + JAVA_TOOL_OPTIONS=-Duser.home=<ws>/.robohome (see
# tools/run-tests.sh); outside the sandbox the defaults below are fine.
export JAVA_HOME="$HOME/.ac-toolchain/jdk-17"
export ANDROID_SDK_ROOT="$HOME/.ac-toolchain/android-sdk"
export ANDROID_HOME=$ANDROID_SDK_ROOT
export PATH="$JAVA_HOME/bin:$ANDROID_SDK_ROOT/platform-tools:$PATH"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"

GRADLE="$HOME/.ac-toolchain/gradle-8.14.5/bin/gradle"
if [[ ! -x "$GRADLE" ]]; then
  echo "gradle 8.14.5 not found at $GRADLE" >&2
  exit 1
fi

cd "$(dirname "$0")/.." || exit 1
if [[ $# -eq 0 ]]; then
  exec "$GRADLE" --console=plain --no-watch-fs test assembleDebug
fi
exec "$GRADLE" --console=plain --no-watch-fs "$@"
