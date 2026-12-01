#!/usr/bin/env bash
# WSL(NixOS) 上でリリース APK をビルドし、Windows 側から adb install しやすい場所へコピーする
set -euo pipefail
cd "$(dirname "$0")"
nix-shell --run "./gradlew --no-daemon assembleRelease"
APK=app/build/outputs/apk/release/app-release.apk
ls -la "$APK"
OUT=/mnt/c/Users/USER/Downloads/lite-launcher.apk
cp "$APK" "$OUT" && echo "copied -> C:\\Users\\USER\\Downloads\\lite-launcher.apk"
