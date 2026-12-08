#!/usr/bin/env bash
# Publishes a new version that the app can install from its "Buscar actualización" menu.
# Usage: ./release.sh 1.2 "Qué cambió"
# 1. Bumps versionCode/versionName in app/build.gradle
# 2. Builds the APK WITHOUT the API key (-PnoKey) and signs it with the same key as the installed app
# 3. Commits, pushes and creates GitHub release v<version> with the APK attached
set -euo pipefail
cd "$(dirname "$0")"
VERSION="$1"; NOTES="${2:-Nueva versión}"
CODE=$(( $(grep -oP 'versionCode \K[0-9]+' app/build.gradle) + 1 ))
sed -i "s/versionCode [0-9]*/versionCode $CODE/; s/versionName \"[^\"]*\"/versionName \"$VERSION\"/" app/build.gradle
# Stockfish engine bundled in the APK (GPLv3, source: https://github.com/official-stockfish/Stockfish/tree/$SF_TAG)
SF_TAG=sf_19
SF_SO=app/src/main/jniLibs/arm64-v8a/libstockfish.so
if [ ! -s "$SF_SO" ]; then
  mkdir -p "$(dirname "$SF_SO")"; TMP=$(mktemp -d)
  curl -sSL -o "$TMP/sf.tar.gz" "https://github.com/official-stockfish/Stockfish/releases/download/$SF_TAG/stockfish-android-arm64-universal.tar.gz"
  tar -xzf "$TMP/sf.tar.gz" -C "$TMP" stockfish/stockfish-android-arm64-universal
  mv "$TMP/stockfish/stockfish-android-arm64-universal" "$SF_SO"; rm -rf "$TMP"
fi
export JAVA_HOME="$(ls -d "$PWD"/_toolchain/jdk/jdk-*)"; export PATH="$JAVA_HOME/bin:$PATH"
./_toolchain/gradle-8.7/bin/gradle assembleRelease -PnoKey --no-daemon -q
APK="MobileAssistant-v$VERSION.apk"
cp app/build/outputs/apk/release/app-release.apk "/tmp/$APK"
if unzip -p "/tmp/$APK" classes*.dex | grep -aq "sk-or-v1"; then echo "ERROR: API key found in APK, aborting"; exit 1; fi
git add -A && git commit -m "Release v$VERSION: $NOTES" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>" && git push
gh release create "v$VERSION" "/tmp/$APK" --title "v$VERSION" --notes "$NOTES"
