#!/usr/bin/env bash
set -euo pipefail

echo "=== HamSeda Release APK Builder ==="

if [ ! -f "release-temp.jks" ] && [ -z "${KEYSTORE_PATH:-}" ]; then
  echo "Generating temporary release keystore..."
  keytool -genkeypair -v \
    -keystore release-temp.jks \
    -storepass hamseda_release \
    -alias hamseda \
    -keypass hamseda_release \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=HamSeda, OU=Mobile, O=HamSeda, L=Tehran, C=IR"
fi

if [ -x "./gradlew" ]; then
  ./gradlew assembleRelease --no-daemon
else
  gradle assembleRelease --no-daemon
fi

mkdir -p dist
APK_SRC="app/build/outputs/apk/release/app-release.apk"
if [ ! -f "$APK_SRC" ]; then
  APK_SRC="app/build/outputs/apk/release/app-release-unsigned.apk"
fi

cp "$APK_SRC" dist/HamSeda-v4.0-release.apk
echo "Build complete:"
ls -lh dist/HamSeda-v4.0-release.apk
