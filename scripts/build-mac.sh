#!/usr/bin/env bash
# Builds one MaxSpeech installer for every Mac (Apple Silicon and Intel). Run on a Mac.
# Output in src-tauri/target/mac/: the .dmg people download, and the .app.tar.gz the in-app
# updater installs (sign that one on the PC that has the update key, see docs/MACOS.md).
set -euo pipefail
cd "$(dirname "$0")/.."

VER="$(node -p "require('./src-tauri/tauri.conf.json').version")"
TARGET=universal-apple-darwin
BUNDLE="src-tauri/target/$TARGET/release/bundle"
OUT=src-tauri/target/mac

rustup target add aarch64-apple-darwin x86_64-apple-darwin
SHERPA_ONNX_LIB_DIR="$(./scripts/mac-speech-lib.sh)"
export SHERPA_ONNX_LIB_DIR

echo "Building MaxSpeech $VER for all Macs..."
rm -rf "$BUNDLE" "$OUT"
npx tauri build --ci --target "$TARGET"

APP="$BUNDLE/macos/MaxSpeech.app"
codesign --verify --deep --strict "$APP"
lipo "$APP/Contents/MacOS/maxspeech" -verify_arch arm64 x86_64

mkdir -p "$OUT"
cp "$BUNDLE/dmg/"*.dmg "$OUT/MaxSpeech_${VER}_mac.dmg"
# Without this, tar adds "._" files that break the app's signature.
COPYFILE_DISABLE=1 tar -czf "$OUT/MaxSpeech_${VER}_mac.app.tar.gz" -C "$BUNDLE/macos" MaxSpeech.app
(cd "$OUT" && shasum -a 256 MaxSpeech_*)
