#!/usr/bin/env bash
# Сборка zmdrop.apk без Gradle: aapt2 + javac + d8 + zipalign + apksigner.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$(ls -1 "$SDK/build-tools" | sort -V | tail -1)"
PLATFORM="$(ls -1 "$SDK/platforms" | grep -E '^android-35$' | head -1)"
[ -n "$PLATFORM" ] || PLATFORM="$(ls -1 "$SDK/platforms" | grep -E '^android-3[3-9]' | sort -V | tail -1)"
AJAR="$SDK/platforms/$PLATFORM/android.jar"
TOOLS="$SDK/build-tools/$BT"

[ -f "$TOOLS/aapt2" ] || { echo "нет aapt2 в $TOOLS"; exit 1; }
[ -f "$AJAR" ] || { echo "нет android.jar для $PLATFORM"; exit 1; }
[ -f libs/core-3.5.3.jar ] || { echo "нет libs/core-3.5.3.jar (ZXing core для QR)"; exit 1; }

echo "=== zmdrop apk · build-tools $BT · $PLATFORM ==="
rm -rf build
mkdir -p build/gen build/classes build/dex

echo "[1/6] ресурсы"
"$TOOLS/aapt2" compile --dir res -o build/res.zip

echo "[2/6] линковка"
"$TOOLS/aapt2" link \
  -o build/base.apk \
  -I "$AJAR" \
  --manifest AndroidManifest.xml \
  -R build/res.zip \
  --java build/gen \
  --min-sdk-version 21 \
  --target-sdk-version 34 \
  --version-code 12 \
  --version-name 2.0.0 \
  --auto-add-overlay

echo "[3/6] javac"
javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options \
  -classpath "$AJAR:libs/core-3.5.3.jar" \
  -d build/classes \
  build/gen/org/zeeg/zmdrop/R.java \
  $(find app/src -name '*.java')

echo "[4/6] d8"
"$TOOLS/d8" --release --lib "$AJAR" --min-api 21 --output build/dex \
  libs/core-3.5.3.jar \
  $(find build/classes -name '*.class')

echo "[5/6] упаковка"
cp build/base.apk build/unaligned.apk
(cd build/dex && "$TOOLS/aapt2" version >/dev/null 2>&1 || true; zip -q ../unaligned.apk classes.dex)
"$TOOLS/zipalign" -f -p 4 build/unaligned.apk build/aligned.apk

echo "[6/6] подпись"
KS="$HOME/.android/debug.keystore"
mkdir -p "$HOME/.android"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$TOOLS/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out zmdrop.apk build/aligned.apk
"$TOOLS/apksigner" verify --print-certs zmdrop.apk | head -4

echo "готово: $(pwd)/zmdrop.apk ($(du -h zmdrop.apk | cut -f1))"
