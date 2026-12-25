#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${1:-$SCRIPT_DIR/../patches/src/main/resources/wgproxy}"

cd "$SCRIPT_DIR"

build_target() {
  local abi="$1"
  local goarch="$2"
  local goarm="${3:-}"

  local dir="$OUT_DIR/$abi"
  mkdir -p "$dir"
  local out="$dir/libwgproxy.so"

  echo "Building $abi (linux/$goarch) -> $out"
  if [[ -n "$goarm" ]]; then
    CGO_ENABLED=0 GOOS=linux GOARCH="$goarch" GOARM="$goarm" \
      go build -trimpath -ldflags="-s -w" -o "$out" .
  else
    CGO_ENABLED=0 GOOS=linux GOARCH="$goarch" \
      go build -trimpath -ldflags="-s -w" -o "$out" .
  fi
  ls -lh "$out"
}

build_target "arm64-v8a"   "arm64"
build_target "armeabi-v7a" "arm" "7"
build_target "x86_64"      "amd64"
build_target "x86"         "386"
