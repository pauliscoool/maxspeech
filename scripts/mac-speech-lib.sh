#!/usr/bin/env bash
# Fetches the on-device speech engine for Macs (Apple Silicon + Intel) and prints its folder.
# Use: export SHERPA_ONNX_LIB_DIR="$(./scripts/mac-speech-lib.sh)"
# The version must match `sherpa-onnx` in src-tauri/Cargo.toml.
set -euo pipefail

NAME="sherpa-onnx-v2.0.3-osx-universal2-static-lib"
SHA256="0fc13991d799a74aee706e736f89e722431233ffd3ac451cd29a8214e499096c"
OUT="$(cd "$(dirname "$0")/.." && pwd)/src-tauri/target/mac-speech"
LIB="$OUT/$NAME/lib"

if [[ ! -d "$LIB" ]]; then
  mkdir -p "$OUT"
  curl -fsSL --retry 3 -o "$OUT/$NAME.tar.bz2" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/$NAME.tar.bz2"
  echo "$SHA256  $OUT/$NAME.tar.bz2" | shasum -a 256 -c - >&2
  tar -xjf "$OUT/$NAME.tar.bz2" -C "$OUT"
fi

# Stop now rather than after a 20 minute build.
for arch in arm64 x86_64; do
  if ! lipo "$LIB/libsherpa-onnx-c-api.a" -verify_arch "$arch"; then
    echo "error: the speech engine in $LIB has no $arch part" >&2
    exit 1
  fi
done
echo "$LIB"
