#!/bin/sh
# Builds the debug APK. Run build-core first: the app links app/libs/magpiecore.aar.

set -eu

TASK="${TASK:-:app:assembleDebug}"
here=$(cd "$(dirname "$0")/.." && pwd)

[ -f "$here/android-app/app/libs/magpiecore.aar" ] || { echo "android-app/app/libs/magpiecore.aar is missing: run scripts/build-core first" >&2; exit 1; }
[ -n "${ANDROID_HOME:-}${ANDROID_SDK_ROOT:-}" ] || [ -f "$here/android-app/local.properties" ] || { echo "set ANDROID_HOME or write android-app/local.properties" >&2; exit 1; }

cd "$here/android-app"
./gradlew "$TASK"
echo "built android-app/app/build/outputs/apk/debug/app-debug.apk"
