#!/usr/bin/env bash
# Sestaví ladicí APK. Použití: scripts/build-apk.sh [release]
set -euo pipefail
cd "$(dirname "$0")/.."
MODE="${1:-debug}"

# Gradle 8.10 potřebuje JDK 17–23. Když systémová Java nevyhovuje, stáhne se Temurin 21 do ~/.local/jdk-21
jv=0
if command -v java >/dev/null; then jv=$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+).*/\1/'); fi
if [ "${jv:-0}" -lt 17 ] || [ "${jv:-0}" -gt 23 ]; then
  JDKDIR="$HOME/.local/jdk-21"
  if [ ! -x "$JDKDIR/bin/java" ]; then
    echo "Systémová Java ($jv) nevyhovuje – stahuji JDK 21 (Temurin) do $JDKDIR"
    mkdir -p "$JDKDIR"
    curl -fL "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse" | tar -xz -C "$JDKDIR" --strip-components=1
  fi
  export JAVA_HOME="$JDKDIR"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
java -version 2>&1 | head -1
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -z "$SDK" ] && [ -d "$HOME/Android/Sdk" ] && SDK="$HOME/Android/Sdk"
if [ -z "$SDK" ] || [ ! -d "$SDK/platforms/android-35" ]; then
  echo "Android SDK nenalezeno – spouštím scripts/setup-sdk.sh"
  bash scripts/setup-sdk.sh
  SDK="$HOME/Android/Sdk"
fi
echo "sdk.dir=$SDK" > local.properties
export ANDROID_HOME="$SDK"
chmod +x gradlew
if [ "$MODE" = release ]; then ./gradlew --no-daemon assembleRelease; else ./gradlew --no-daemon assembleDebug; fi
mkdir -p dist
cp app/build/outputs/apk/"$MODE"/*.apk dist/ 
echo; echo "Hotovo:"; ls -1 dist/*.apk
echo "Instalace do telefonu (USB ladění): adb install -r dist/app-$MODE.apk"
