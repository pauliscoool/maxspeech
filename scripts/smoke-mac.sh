#!/usr/bin/env bash
# Installs the built .dmg like a user would, starts the app and checks that it comes up.
# Leaves a screenshot and the app's logs in src-tauri/target/mac/smoke/. Meant for a build
# machine: it replaces /Applications/MaxSpeech.app.
set -euo pipefail
cd "$(dirname "$0")/.."

OUT="$PWD/src-tauri/target/mac"
SMOKE="$OUT/smoke"
LOGS="$HOME/Library/Application Support/MaxSpeech/logs"
mkdir -p "$SMOKE"

save() {
  screencapture -x "$SMOKE/screen.png" || echo "No screenshot (no screen on this machine)"
  cp "$LOGS"/* "$SMOKE/" 2>/dev/null || true
  cp "$HOME/Library/Logs/DiagnosticReports/"*axspeech* "$SMOKE/" 2>/dev/null || true
}
trap save EXIT

VOLUME="$(hdiutil attach -nobrowse "$OUT"/MaxSpeech_*_mac.dmg | awk -F'\t' '/\/Volumes\//{print $NF}')"
rm -rf /Applications/MaxSpeech.app
cp -R "$VOLUME/MaxSpeech.app" /Applications/
hdiutil detach "$VOLUME" >/dev/null

rm -f "$LOGS/session.log"
open /Applications/MaxSpeech.app
for _ in $(seq 30); do
  sleep 1
  grep -q "App ready" "$LOGS/session.log" 2>/dev/null && break
done
# A crash in a window or in the shortcut lookup shows up shortly after "ready".
sleep 10

cat "$LOGS/session.log"
grep -q "App ready" "$LOGS/session.log"
pgrep -x maxspeech >/dev/null
if [[ -s "$LOGS/crash.log" ]]; then
  cat "$LOGS/crash.log"
  exit 1
fi
echo "MaxSpeech started and stayed up."
