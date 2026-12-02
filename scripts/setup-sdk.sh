#!/usr/bin/env bash
# Stáhne Android command-line tools a nainstaluje SDK platformu + build-tools do ~/Android/Sdk
set -euo pipefail
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
ZIP="commandlinetools-linux-11076708_latest.zip"
mkdir -p "$SDK/cmdline-tools"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  tmp="$(mktemp -d)"
  curl -fL -o "$tmp/$ZIP" "https://dl.google.com/android/repository/$ZIP"
  unzip -q "$tmp/$ZIP" -d "$tmp"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi
export PATH="$SDK/cmdline-tools/latest/bin:$PATH"
yes | sdkmanager --licenses >/dev/null || true
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
echo "SDK připraveno v $SDK"
echo "export ANDROID_HOME=$SDK"
