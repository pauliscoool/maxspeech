# MaxSpeech on a Mac

One installer works on every Mac from macOS 11 (Apple Silicon and Intel).

## Build it without owning a Mac

GitHub Actions is locked for billing, so the build runs on [Codemagic](https://codemagic.io), which lends a
Mac for 250 free minutes a month on a personal account.

1. Sign up at codemagic.io with GitHub and add the `maxspeech` repo (once).
2. Start a build: workflow **MaxSpeech for Mac**, and the branch to build. `codemagic.yaml` holds the recipe. No secrets needed.
3. Download `MaxSpeech_<version>_mac.dmg` and `MaxSpeech_<version>_mac.app.tar.gz`. Look at `screen.png` and
   `session.log` too: the build installs the app, starts it and checks that it stays up.

On a real Mac: `npm ci && ./scripts/build-mac.sh`. The files land in `src-tauri/target/mac/`.

## Publish it

The website must answer `/api/update?for=mac` first (maxspeech-site, `app/main.py`).

1. Go through the macOS part of [SMOKE_CHECKLIST.md](SMOKE_CHECKLIST.md) on a real Mac.
2. Sign the updater archive on the PC that has the update key. Never put that key on Codemagic:
   `npx tauri signer sign -f src-tauri/keys/maxspeech.key -p "" <the .app.tar.gz>`
3. Upload with the site's `scripts/upload_release.py <version> mac=<dmg> mac-app=<tar.gz> mac-app-sig=<tar.gz.sig>`, in one command.
4. Change the site's `/mac` page, which says "Not on Mac yet".

## First start

The app is not signed with a paid Apple Developer ID, so macOS blocks the first start: open it once, then
**System Settings > Privacy & Security > Open Anyway**.

| Permission | Why | When |
|---|---|---|
| Microphone | Hearing the dictation | macOS asks at the first recording |
| Accessibility | Pasting into other apps, and reading the window title for the app's tone | First setup and Settings > Shortcut show a button until it is on |

Without the paid ID, macOS sees every update as a different app and forgets Accessibility: turn MaxSpeech off
and on again there. An Apple Developer ID ($99 a year) removes both annoyances: set `signingIdentity`
in `tauri.conf.json` and add notarization to the build.

## What differs from Windows

- Shortcut: **Ctrl + Shift + Space**. Shortcuts of only modifier keys (Ctrl + Win) and mouse buttons are Windows-only, and the shortcut isn't synced with the account.
- No typing autocorrect: it listens to the Windows keyboard.
- The app is in the Dock only while a window is open; otherwise it is in the menu bar. That lets the pill appear over full-screen apps.
- The on-device speech engine is built in; on Windows it is downloaded with the model.

The Mac system calls are in `src-tauri/src/mac.rs`, the settings in `src-tauri/tauri.macos.conf.json`.
