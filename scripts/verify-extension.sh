#!/usr/bin/env bash
set -euo pipefail

# Compiles extensions/wireguard against Android SDK + cronet-stub and runs JVM unit tests.
# Requires JDK 17+ (javac/java) and ANDROID_HOME (or ANDROID_SDK_ROOT) with any installed platforms/android-*/android.jar.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"

if [[ -z "$SDK_DIR" ]]; then
  echo "ERROR: ANDROID_HOME or ANDROID_SDK_ROOT must be set." >&2
  exit 1
fi

ANDROID_JAR="$(find "$SDK_DIR/platforms" -maxdepth 2 -name "android.jar" 2>/dev/null | sort -V | tail -n1)"
if [[ -z "$ANDROID_JAR" || ! -f "$ANDROID_JAR" ]]; then
  echo "ERROR: android.jar not found under $SDK_DIR/platforms" >&2
  exit 1
fi

TMP_OUT="$(mktemp -d)"
trap 'rm -rf "$TMP_OUT"' EXIT

STUB_CLASSES="$TMP_OUT/stub-classes"
EXT_CLASSES="$TMP_OUT/ext-classes"
TEST_CLASSES="$TMP_OUT/test-classes"
mkdir -p "$STUB_CLASSES" "$EXT_CLASSES" "$TEST_CLASSES"

echo "==> Using Android SDK stub: $ANDROID_JAR"

echo "==> Compiling cronet-stub..."
mapfile -t STUB_SRCS < <(find "$ROOT_DIR/cronet-stub/src/main/java" -name "*.java" | sort)
javac -encoding UTF-8 --release 17 -cp "$ANDROID_JAR" -d "$STUB_CLASSES" "${STUB_SRCS[@]}"

echo "==> Compiling extensions/wireguard..."
mapfile -t EXT_SRCS < <(find "$ROOT_DIR/extensions/wireguard/src/main/java" -name "*.java" | sort)
javac -encoding UTF-8 --release 17 -Xlint:deprecation -cp "$ANDROID_JAR:$STUB_CLASSES" -d "$EXT_CLASSES" "${EXT_SRCS[@]}"

echo "==> Compiling & running WireGuardConfigTest..."
mapfile -t TEST_SRCS < <(find "$ROOT_DIR/extensions/wireguard/src/test/java" -name "*.java" | sort)
javac -encoding UTF-8 --release 17 -cp "$ANDROID_JAR:$STUB_CLASSES:$EXT_CLASSES" -d "$TEST_CLASSES" "${TEST_SRCS[@]}"
java -cp "$TEST_CLASSES:$EXT_CLASSES:$STUB_CLASSES:$ANDROID_JAR" app.ytmwg.extension.WireGuardConfigTest
