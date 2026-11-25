#!/usr/bin/env bash
# Build the debug APK with Unity's bundled JDK + Gradle 9.1 and install it on the Shield.
# Usage (Git Bash):  ./build-install.sh            build + install + start
#                    ./build-install.sh build      build only
set -euo pipefail
U="/c/Program Files/Unity/Hub/Editor/6000.5.2f1/Editor/Data/PlaybackEngines/AndroidPlayer"
DEVICE="${DEVICE:-192.168.0.13:5555}"
export JAVA_HOME="$(cygpath -w "$U/OpenJDK")"
unset ANDROID_HOME ANDROID_SDK_ROOT   # sdk.dir comes from local.properties
cd "$(dirname "$0")"

"$U/OpenJDK/bin/java" -cp "$U/Tools/gradle/lib/gradle-launcher-9.1.0.jar" \
  org.gradle.launcher.GradleMain --no-daemon assembleDebug

[ "${1:-}" = "build" ] && exit 0

adb -s "$DEVICE" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$DEVICE" shell cmd notification allow_listener com.newgen.launcher/com.newgen.launcher.MediaListenerService
adb -s "$DEVICE" shell am start -n com.newgen.launcher/.MainActivity
