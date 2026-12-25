# MaxSpeech

Cross-platform voice-to-text dictation app (Tauri v2 + React) for **Windows**, **macOS**, and **Linux**.

## Install

Download the latest build from **[Releases](https://github.com/pauliscoool/maxspeech/releases/latest)**:

| Platform | Artifact |
|----------|----------|
| Windows | `MaxSpeech_*_x64-setup.exe` (NSIS) or `.msi` |
| macOS | `.dmg` (Apple Silicon and Intel), see [docs/MACOS.md](docs/MACOS.md). |
| Linux | `.AppImage` or `.deb` |

After install, create an account / sign in. Accounts and settings sync to the dedicated **MaxSpeech** Supabase project. Dictation history on the Home page stays on this device unless you’re on the Max plan.

**Hotkeys:** Windows default is **Ctrl + Win**. macOS and Linux default to **Ctrl + Shift + Space**.

## Platform notes

- **macOS:** The first start needs System Settings > Privacy & Security > Open Anyway. Accessibility is required to paste into other apps. See [docs/SMOKE_CHECKLIST.md](docs/SMOKE_CHECKLIST.md).
- **Linux:** See [docs/LINUX.md](docs/LINUX.md) for build deps. X11 is recommended for global paste/hotkeys; Wayland has limits.
- **Windows:** See [STORE.md](STORE.md) for SmartScreen / Store packaging notes.

## Auto-updates

The app checks for updates on launch (and periodically) using:

1. **Signed Tauri updater** — `https://github.com/pauliscoool/maxspeech/releases/latest/download/latest.json` (needs GitHub Actions + signing key)
2. **Fallback manifest** — `https://maxspeech.vercel.app/updates/latest.json` (platform URLs under `platforms`) and the GitHub Releases API

When a newer version is found, a banner appears in the app. Signed releases install in-app; otherwise Download opens the installer for the current OS (Windows `.exe`, Mac `.dmg`, or Linux AppImage).

> **Note:** If GitHub Actions is locked by a billing issue, tag pushes won't auto-publish. Build locally (`scripts/build-installer.ps1` / `scripts/build-mac.sh` / Linux scripts), copy into `website/downloads/`, update `website/updates/latest.json`, and optionally `gh release upload`.

## Develop

```bash
npm install
npm run tauri dev
```

```bash
npm run tauri build
```

On a Mac, prefer `./scripts/build-mac.sh` (one installer for Apple Silicon and Intel, see docs/MACOS.md).

CI runs on Windows, macOS, and Ubuntu (compile + frontend). Tagged releases package all three platforms.

## Release

1. Bump `version` in `src-tauri/tauri.conf.json` (and `package.json` if needed)
2. Push a tag: `git tag v0.1.0 && git push origin v0.1.0`
3. GitHub Actions builds installers for Windows / macOS / Linux and uploads them + `latest.json`
