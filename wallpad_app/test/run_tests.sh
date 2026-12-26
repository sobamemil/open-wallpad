#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$(cd "$DIR/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
PLATFORM="$SDK/platforms/android-35/android.jar"
OUT="$(mktemp -d "${TMPDIR:-/tmp}/wallpad-test.XXXXXX")"
trap 'rm -rf "$OUT"' EXIT

mkdir -p "$OUT/typecheck" "$OUT/test-classes" "$OUT/json-stubs" "$OUT/universal-classes" "$OUT/empty"

echo "[1/4] Typechecking all production Java sources (Java 8 target)..."
PROD_JAVA_FILES=$(find "$APP_DIR/src" "$APP_DIR/build/gen" -name '*.java')
javac --release 8 -Xlint:-options -encoding UTF-8 \
  -classpath "$PLATFORM" \
  -d "$OUT/typecheck" \
  $PROD_JAVA_FILES
echo "Production typecheck OK"

echo "[2/4] Compiling and running WallpadBridgeService & SipIntercomBridge tests..."
STUB_JAVA_FILES=$(find "$DIR/stubs" -name '*.java')
BRIDGE_TEST_FILES="$DIR/src/com/sobamemil/wallpad/WallpadBridgeServiceTest.java $DIR/src/com/sobamemil/wallpad/SipIntercomBridgeTest.java"
javac --release 8 -Xlint:-options -encoding UTF-8 \
  -classpath "$OUT/empty" \
  -d "$OUT/test-classes" \
  $STUB_JAVA_FILES "$APP_DIR/src/com/sobamemil/wallpad/ThemePackManager.java" "$APP_DIR/src/com/sobamemil/wallpad/WallpadBridgeService.java" "$APP_DIR/src/com/sobamemil/wallpad/SipIntercomBridge.java" $BRIDGE_TEST_FILES

java -cp "$OUT/test-classes" com.sobamemil.wallpad.WallpadBridgeServiceTest
java -cp "$OUT/test-classes" com.sobamemil.wallpad.SipIntercomBridgeTest

echo "[3/4] Compiling and running UniversalWallpadTest (real production classes + loopback HTTP E2E)..."
JSON_STUB_FILES=$(find "$DIR/stubs/org/json" -name '*.java')
javac --release 8 -Xlint:-options -encoding UTF-8 \
  -classpath "$OUT/empty" \
  -d "$OUT/json-stubs" \
  $JSON_STUB_FILES

javac --release 8 -Xlint:-options -encoding UTF-8 \
  -classpath "$OUT/json-stubs:$OUT/typecheck:$PLATFORM" \
  -d "$OUT/universal-classes" \
  "$DIR/src/com/sobamemil/wallpad/UniversalWallpadTest.java" \
  "$DIR/src/com/sobamemil/wallpad/QrAndThemeTest.java" \
  "$DIR/src/com/sobamemil/wallpad/CrashReporterTest.java" \
  "$DIR/src/com/sobamemil/wallpad/ThemePackTest.java"

java -cp "$OUT/universal-classes:$OUT/json-stubs:$OUT/typecheck:$PLATFORM" com.sobamemil.wallpad.UniversalWallpadTest
java -cp "$OUT/universal-classes:$OUT/json-stubs:$OUT/typecheck:$PLATFORM" com.sobamemil.wallpad.QrAndThemeTest
java -cp "$OUT/universal-classes:$OUT/json-stubs:$OUT/typecheck:$PLATFORM" com.sobamemil.wallpad.CrashReporterTest
java -cp "$OUT/universal-classes:$OUT/json-stubs:$OUT/typecheck:$PLATFORM" com.sobamemil.wallpad.ThemePackTest

echo "[4/4] Running card JS regression tests..."
REPO_ROOT="$(cd "$DIR/../.." && pwd)"
CARD_JS="$REPO_ROOT/.tmp_ha_staging/new/wallpad-intercom-card.js"
if [ -f "$CARD_JS" ]; then
  node "$DIR/wallpad_intercom_card.test.js" "$CARD_JS"
else
  echo "SKIP: $CARD_JS not present"
fi
