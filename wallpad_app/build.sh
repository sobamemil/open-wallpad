#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
BUILD="$DIR/build"
KEYSTORE="$DIR/keystore.jks"
KS_PASS="${WALLPAD_KEYSTORE_PASS:-}"
KS_ALIAS="${WALLPAD_KEY_ALIAS:-wallpad}"

if [ -f "$KEYSTORE" ] && [ -z "$KS_PASS" ]; then
  echo "ERROR: WALLPAD_KEYSTORE_PASS must be set when signing with existing keystore: $KEYSTORE" >&2
  exit 1
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/res_compiled" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$DIR/assets"

# Stage runtime config into assets/config.json (gitignored).
# Optional so open-source and CI builds work cleanly without private files.
if [ -f "$DIR/local_config.json" ]; then
  echo "Using local_config.json for assets/config.json"
  cp "$DIR/local_config.json" "$DIR/assets/config.json"
else
  echo "No local_config.json found; generating empty {} assets/config.json (Standalone default)"
  printf '{}\n' > "$DIR/assets/config.json"
fi

# Generate debug/release signing key once if absent
if [ ! -f "$KEYSTORE" ]; then
  if [ -z "$KS_PASS" ]; then
    KS_PASS="$(openssl rand -hex 16)"
    echo "Generated ephemeral password for new dev keystore."
  fi
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=Wallpad, OU=Home, O=SelfHosted, C=KR"
fi

echo "[1/5] Compiling resources with aapt2..."
"$BT/aapt2" compile --dir "$DIR/res" -o "$BUILD/res_compiled/resources.zip"

echo "[2/5] Linking APK base & R.java..."
"$BT/aapt2" link \
  -o "$BUILD/app.unaligned.apk" \
  -I "$PLATFORM" \
  --manifest "$DIR/AndroidManifest.xml" \
  -A "$DIR/assets" \
  --java "$BUILD/gen" \
  --min-sdk-version 25 \
  --target-sdk-version 25 \
  -R "$BUILD/res_compiled/resources.zip" \
  --auto-add-overlay

echo "[3/5] Compiling Java sources (Java 8 bytecode)..."
JAVA_FILES=$(find "$DIR/src" "$BUILD/gen" -name "*.java")
javac --release 8 -encoding UTF-8 \
  -classpath "$PLATFORM" \
  -d "$BUILD/classes" \
  $JAVA_FILES

echo "[4/5] Converting classes to DEX with d8..."
CLASS_FILES=$(find "$BUILD/classes" -name "*.class")
"$BT/d8" \
  --min-api 25 \
  --lib "$PLATFORM" \
  --output "$BUILD/dex" \
  $CLASS_FILES

echo "[5/5] Packaging, aligning, and signing APK..."
(cd "$BUILD/dex" && zip -q "$BUILD/app.unaligned.apk" classes*.dex)
"$BT/zipalign" -f -p 4 "$BUILD/app.unaligned.apk" "$BUILD/app.aligned.apk"
"$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KS_PASS" \
  --out "$BUILD/wallpad-home.apk" \
  "$BUILD/app.aligned.apk"

"$BT/apksigner" verify "$BUILD/wallpad-home.apk"
ls -lh "$BUILD/wallpad-home.apk"
echo "BUILD SUCCESS: $BUILD/wallpad-home.apk"
