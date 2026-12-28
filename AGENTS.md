# AGENTS.md — MaxSpeech

Guidance for AI coding agents (Claude Code, Cursor, Windsurf, Copilot Chat, etc.) working in this repo. Read it fully before editing.

## What this is

**MaxSpeech** is a cross-platform dictation app: a desktop app (Tauri v2 + React + Rust) and a native Android app (Kotlin + Compose). Hold a hotkey (or the floating mic on Android), speak, and text is transcribed, cleaned up, then pasted into the focused app.

- Product site, downloads and updates: https://maxspeech.maximus-dev.com (repo `maxspeech-site`). Vercel is disconnected since 2026-12-28: never deploy there. `website/` is the old site.
- GitHub: https://github.com/pauliscoool/maxspeech
- Cloud auth/settings: dedicated Supabase project **MaxSpeech** (`eqvmjmejcwkrylqyglfm`) — not Maximus-Dev

## How to work (mandatory workflow)

1. **Always keep a to-do list.** For any request that edits files or runs more than one command, write the full task list first (as many items as the work needs — 20+ is fine), keep exactly one item in progress, and tick items off as they finish. Update the list when the plan changes. Never work from memory of "what's left".
2. **Investigate before building.** Read the code and the git history that touches the area. Check `git branch -a`, `git log --all -- <path>` and GitHub before assuming the code in the working tree is the newest version (see "Android source of truth").
3. **Reproduce, then fix the root cause.** Use `adb logcat -b crash` on Android and the app logs on desktop. Fix where all callers route through, not at one call site.
4. **Verify on the real target.** Build → install → look at it. For Android that means a screenshot from the phone (`adb exec-out screencap -p`), not "it compiled". For desktop, confirm the installed binary is the new one.
5. **Run commands yourself.** If a command can be run from here, run it; do not hand the user shell steps.
6. **Report honestly.** Say what was built, what was verified, what was not. Never claim a device check you did not do.
7. **Git hygiene.** Commit only when asked or when the batch is done per "Ship" below; never force-push, never skip hooks, never commit `.env`, keystores or API keys. Do not touch uncommitted work you did not make; use a separate `git worktree` for side investigations.
8. **Keep this file accurate.** When behaviour, branches, versions or rules change, update this file in the same batch.

## New work, new PR (strict)

Paul does not want everything on one PR. This is not optional, and nobody has to ask for it.

1. **New branch and new PR** for every new feature, every separate fix, and every new day. Work from yesterday that goes on today also gets a new branch and PR.
2. **Check before the first edit:** `git status -sb`, `gh pr list` and today's date. If the current PR is about something else, or was opened on an earlier day, switch to a new branch first.
3. **The only exception:** a same-day correction of the same work (a bug in it, a review comment, a failed check) stays on its PR. If in doubt, make a new PR.
4. **Start from the newest branch**, not from `master`, while the open PRs are still stacked, and name the PR it builds on in the description.
5. **Never merge without Paul's yes.** End every task with the link to its PR.

## Stack

| Layer | Tech |
|-------|------|
| Desktop shell | Tauri 2 (tray icon, global shortcuts, updater, autostart) |
| Desktop UI | React 19 + TypeScript + Vite + Tailwind 4 |
| Desktop backend | Rust (`src-tauri/`) |
| Android | Kotlin + Jetpack Compose (`android/`), accessibility service + floating mic overlay |
| STT | Deepgram Nova-3 (streaming + batch) |
| Cleanup | Deepgram voice agent with a `deliver_text` function call (prompt in `shared/dictation/agent_cleanup.txt`); local cleanup as fallback |
| Polish / rewrite (desktop) | OpenAI/OpenRouter `gpt-6-luna` (`pipeline/openai_llm.rs`) |
| Local DB | SQLite (desktop `rusqlite`), Room (Android) |
| Auth / sync | Supabase (`src/lib/auth.ts`, `cloudSync.ts`, Android `AuthRepository`/`CloudSync`) |

## Layout

```
src/                     React UI (Shell, Overlay, Settings, Style, …)
src/lib/                 auth, updater, plan, appNames, theme, …
src-tauri/src/           Rust: main, hotkey, audio, pipeline, store, stt, …
src-tauri/src/profiles/  App-tone preset seeds
android/                 Android app (see "Android source of truth")
shared/dictation/        Prompts, rules, keyterms shared by desktop AND Android (Android bundles it as assets)
website/                 Static marketing site + downloads/ + updates/latest.json
docs/                    Smoke / Linux notes
scripts/                 build-installer.ps1, bump-patch-version.mjs, …
```

## Commands

```bash
npm install
npm run tauri dev          # develop desktop
npm run tauri build        # release installers (NSIS/MSI on Windows)
```

Installer output (Windows): `src-tauri/target/release/bundle/nsis/MaxSpeech_*_x64-setup.exe`

Desktop builds are slow (web UI + full Rust release + NSIS ≈ 3 min). Batch your changes before building.

Android (from `android/`; on Windows use PowerShell, `--no-daemon` avoids a loopback error seen with the Bash tool):

```powershell
.\gradlew.bat assembleRelease -q --no-daemon
adb install -r app\build\outputs\apk\release\app-release.apk
```

## Android source of truth (READ THIS)

The **newest Android app** (0.5-beta lineage: new theme, plan screen, mic-look settings, keyboard dock bar, floating mic controller, Home/Dictionary/Snippets/Style/Settings tabs, cloud sign-in) lives on the GitHub branch **`fix/android-dictation-button`**. Local worktree: `../max-speech-android-newest` on branch `android-newest` (tracks it).

The `android/` folder on `fix/faithful-dictation`, `windows` and `master` is an **older lineage** (old theme, fewer screens). Do **not** build or install Android from those branches. Before any Android work, confirm `git merge-base --is-ancestor origin/fix/android-dictation-button HEAD`; if it fails, work in the `android-newest` worktree or merge that branch first.

Android facts:

- Package `com.maxspeech.android`, debug-signed (updates install over each other). Installing a lower `versionCode` needs an uninstall first, so always bump `versionCode`.
- The phone may also have a Samsung **Secure Folder** (user 150) that `adb` cannot see; an old copy there must be removed by the user.
- Samsung marks the accessibility service as *crashed* after an install/crash and will not rebind it. Fix: toggle it off then on via `settings put secure enabled_accessibility_services`, then check `dumpsys accessibility | grep Crashed`.
- The floating mic needs: accessibility service on, "Display over other apps" allowed, mic permission, and a signed-in cloud account.
- Compose in an overlay window needs the ViewTree lifecycle/savedstate/viewmodel owners on the **root view** added to the `WindowManager`, not only on the `ComposeView`; otherwise the process crashes when the overlay attaches.
- The floating mic hides over password fields and in banking / password-manager apps (`SENSITIVE` in `InjectAccessibilityService`). A mic that returns digital silence for 2.5 s ends the take with "No sound from the mic".
- Check crashes with `adb logcat -b crash`, and read `dumpsys activity services com.maxspeech.android` to see whether `OverlayService` and the accessibility service are live.

## Android UI rules

- **Every visible text is a string resource** in `res/values/strings.xml` plus all 19 `values-xx` files (20 app languages, `AppLocale.ALL` = `res/xml/locales_config.xml`). `AppLanguagesTest` fails when a language misses a key or a placeholder. Outside an Activity use `AppLocale.text(...)`; format numbers with `AppLocale.forNumbers()`. Write words, not plurals that break in other languages. Voice-command phrases stay English.
- **Settings are separate menus** (`SettingsPage` in `SettingsScreen.kt`). A new option is one line in `data/Opt.kt` (key, allowed values, default first), read with `settings.isOn(Opt.X)` / `settings[Opt.X]`, and shown with `OptToggle` / `OptChoice`. Never add an option that does nothing. Privacy options are kept by Reset (`KEEP_ON_RESET`) and enforced hourly by `DictationController.applyRetention()`.
- **Ask before deleting:** every delete, remove, reset, log out and the Fast Speech download opens `ConfirmDialog` first (`destructive = false` for the download). Desktop does the same with `ConfirmModal`.
- **Pages open through `SlideNav`** (slides, follows the finger on swipe back, mirrors for Arabic, instant when animations are off). Never swap a page instantly.
- **Icons are `MsIcon(Ico.X)`**: 24x24 line icons whose own parts move once on tap; the button itself does not jump. Material icons are not used in the app UI.
- **Dictation languages:** `data/SttLanguages.kt` (53) must match desktop `src/lib/sttLanguages.ts` and `deepgram.rs ALLOWED_CODES`. Every code was accepted by Nova-3; `xh` was refused.
- Check for updates has a 5 s pause between taps.

## Testing without a phone

- **Dictation eval (no device):** `cd scripts/dictation-eval; npm i; node eval.mjs [filter] --realtime` speaks each case in `cases.json` with Deepgram TTS, streams it through Nova-3 with the Android params, applies `asr_phrase_fixes.txt`, then runs the real agent cleanup prompt. Use `--realtime`: faster-than-real-time streaming makes Nova-3 drop words and gives false failures. Add a case whenever a user reports a mis-typed phrase.
- **Multilingual eval:** `node ml-eval.mjs [filter] [--runs=N] [--keyterms-ab] [--agent]` streams mixed-language Aura-2 clips (en/es/fr/de/it/nl/ja) with each app's old and new language params and prints WER plus the share of words tagged outside the picked languages. Drop your own `clips/<id>.wav` (16 kHz mono) + `<id>.json` `{"langs":[...],"ref":"..."}` for Cyrillic and other languages Aura-2 can't speak; `clips/` is git-ignored.
- **Emulator:** AVD `maxspeech_test` (API 35 Google APIs x86_64, WHPX). Boot headless: `emulator -avd maxspeech_test -no-window -no-snapshot-save -gpu swiftshader_indirect`; then `adb -s emulator-5554 install -r …`, grant `RECORD_AUDIO`, `appops set … SYSTEM_ALERT_WINDOW allow`, and enable the accessibility service via `settings put secure enabled_accessibility_services`. The emulator can't hear a real voice, so accuracy is tested with the eval above and UI flows on the emulator.
- **Eval strength:** `node eval.mjs --realtime --level=light|high` reads the Strength text from `AgentEnhanceClient.levelLine`.
- **ARTEMIS** (google/artemis, cloned at `%LOCALAPPDATA%\artemis-src\artemis`, `uv sync` done) drives a device from natural-language tasks over MCP. It needs an LLM key in its own `.env` before its agent tools work.

## Transcription rules (desktop AND Android — keep them identical)

1. **Deepgram Nova-3 with `numerals=false`.** Spoken numbers stay words ("one", "two", "seven"). Never turn on `numerals=true`.
1a. **Language:** one picked language streams with its own Nova-3 model; two or more use `language=multi` plus a `language_hint` per pick (desktop `deepgram::resolve_language`/`language_hints`, Android `SttLanguages.resolve`). Unhinted multi picks from 55 languages (German came back as Norwegian). Free plan stays single-language. If `multi` still returns mostly a script none of the picks use (quiet English typed as Persian), the clip is re-transcribed in the primary language (`deepgram::off_language` / `SttLanguages.offLanguage`).
1b. **On-device speech (offline):** Parakeet TDT 0.6B v3 int8 through sherpa-onnx 2.0.3 (English + 24 European languages; `local_models::LANGUAGES` / `LocalModels.LANGUAGES`). Used when "Use local model" is on, or automatically when the cloud is unreachable (desktop: cloud batch retry fails; Android: no validated network at start, or batch `Unreachable`). On-device takes skip the cloud AI pass: built-in cleanup + dictionary/snippets/style only. Desktop links the sherpa import libs in `src-tauri/vendor/sherpa-onnx` (`.cargo/config.toml` sets `SHERPA_ONNX_LIB_DIR`) and delay-loads the DLLs (`build.rs`); the DLL tarball downloads with the model and is unpacked by System32 `tar.exe` into `models/engine`, then `LoadLibraryW` by full path (System32 has its own onnxruntime.dll). Android uses the static-onnxruntime AAR in `android/app/libs`, abiFilters arm64-v8a + x86_64. Measured: i7-10610U 9.1 s clip in 1.3 s (load 4 s); emulator x86_64 4 cores 3.7 s (load 10.6 s, ~940 MB PSS). Rejected: Whisper small (real-time on the laptop) and a local Qwen3.5-0.8B cleanup (dropped words, ignored self-corrections, ~2.6 s). Real-model tests: desktop `cargo test --release local_stt -- --ignored` with MAXSPEECH_TEST_MODELS/ENGINE/WAV; Android `LocalSpeechDeviceTest` (debug build, models pushed with run-as).
2. **Faithful dictation.** Fix ASR mistakes only when the intended word is clear; keep the speaker's own words, slang and voice; remove fillers, stutters and apply spoken self-corrections; never add, summarize, translate, or answer the text. Never emit profanity from a clean near-homophone.
3. **Casual number style:** zero–twenty as words; digits for times, codes, versions, prices and numbers above twenty (prompt rule 7).
3b. **Cleanup strength** (`cleanup_level`: light / medium / high, default medium). Medium is the bare shared prompt; light and high add one "Strength:" line. Keep the text identical in Android `AgentEnhanceClient.levelLine` and desktop `tone.rs level_line`.
4. **Prompts are shared.** Edit `shared/dictation/*` once; both platforms consume it. Keep `agent_cleanup.txt` and the local rules in `LocalCleanup` consistent.
5. **No auto-learning junk.** Never auto-add everyday words to the dictionary or learn "heard → meant" pairs on your own. Learned pairs are passed as empty. Dictionary entries are user-added only.
6. **Paste once.** Enhance (agent cleanup, prewarmed while the user speaks) and inject a single time. Do not paste a quick draft and then replace it — it caused erase/rewrite flicker and double-pasted text when the user sent a message right after dictating. Desktop: fall back to local cleanup if the agent is slow, then paste once.
7. **Keep history/Supabase off the paste path.** Save history and usage after pasting.
8. **Latency target:** feel faster than Wispr Flow — streaming STT, prewarmed agent, short hotkey-release trail, minimal work between release and paste.

## Sound and haptics (Android)

- The start/stop click (`SoundCue`, `R.raw.bubble_click`) defaults to **10% volume** (`soundVolume = 0.1f` in `SettingsRepository`, both the data class default and the stored-value fallback). Never raise the default.
- **No sound when the app opens.** `DictationController.cancel()` is called by the UI on launch/sign-out; it must stay silent (no click, no haptic) unless a dictation session was active. Only start, stop and a real cancel may click.
- Play the stop click only after the mic is closed so it never lands in the recording.

## Product rules agents should respect

1. **Tray-first (desktop):** Closing the main window hides to tray; do not quit the process. Quit only via tray **Quit**.
2. **Login autostart:** Autostart launches with `--autostart`. Setting **Show window at login** (`open_window_on_launch`) defaults **off**. Manual opens always show the UI.
3. **Local login:** Desktop auth screen has **Continue locally** — offline mode without Supabase. The newest Android requires cloud sign-in.
4. **App tones:** Style profiles match foreground exe + optional window title; title-specific rules beat bare-exe. Seed is insert-if-missing (never overwrite user tone/enabled).
5. **Hotkeys (Windows):** Low-level hook for modifier combos like Ctrl+Win; ignore injected keys; keep modifiers reconciled so Ctrl does not get stuck.
6. **Mic:** Fuzzy device name matching; Bluetooth-friendly tests; live level events.
6a. **Voice level:** One leveler (desktop `src-tauri/src/leveler.rs`, Android `VoiceLeveler.kt`; same constants, mirrored tests: change both) feeds the cloud models, the saved recording, the bars and every voice check. The on-device model gets the same stretch of the untouched mic (`raw_pcm` / `rawCapture`, same sample positions): any gain costs it words (8.7% word errors leveled, 6.2% untouched). It holds the voice at about -20 dBFS at any distance. Never mute quiet audio: the old near-field gate zeroed far speech and quadrupled the word errors. `has_voice`, `next_cut` and Android `heardVoice` expect leveled audio. The desktop mic keeps a 2 s buffer and a time-critical thread, because a busy CPU used to drop seconds of a take. Digital zeros are not a quiet room: the noise floor skips them, and the last take's room counts for the first 0.5 s, because a take can open mid-word.
7. **Updates:** Installed apps read our own server, https://maxspeech.maximus-dev.com (repo `maxspeech-site`, runbook in its AGENTS.md). Desktop: Tauri updater endpoint `/api/update` (30 min checks + banner in `Shell.tsx`, below the title bar); `win_update::install_update` downloads, the plugin verifies the signature (key `src-tauri/keys/maxspeech.key`, gitignored, no password), then the reinstaller swaps the app. Never add an unsigned fallback. Android: `data/Updater.kt` + `ui/UpdateBar.kt` use `/api/releases` and `/download/android`.
8. **Secrets:** Never commit `.env`, signing private keys, or API keys. `.env.example` is the template; add any new env key there.
9. **No user API keys in product UI:** MaxSpeech is a paid SaaS. Do **not** expose Deepgram/LLM key fields in Settings on Android or desktop. Speech/enhance use **Maximus Dev company keys** only. Free tier shows a persistent **Upgrade now** banner at the top of every main page.
10. **Free plan:** 2 minutes of recording every rolling 24 hours. Paid tiers keep weekly word caps.
11. **About / privacy copy:** Say we use Maximus Dev company API keys for speech models, and that user content is **not** used for training.
12. **UI:** Dark, zinc-900 base with cyan/blue accents; touch-friendly (apps are used on a phone in the field); flat, no heavy chrome.

## Ship when a batch is done

After app changes are complete and no further sub-work is in flight:

1. Bump the version everywhere (see "Version / release") — Android also bumps `versionCode`.
2. Desktop: build the installer (`scripts/build-installer.ps1`), silent-install on this machine, confirm the app launches and the binary is the new one.
3. Android: build the release APK **from the newest-lineage branch**, `adb install -r`, re-check the accessibility service is not "Crashed", grant mic + overlay, take a screenshot, confirm the floating mic shows over the keyboard.
4. Commit and push (never giant EXEs; never force-push).
5. Uploading a release to the update server (runbook: AGENTS.md of `maxspeech-site`) needs Paul's yes.

## Env

Copy `.env.example` → `.env`: `VITE_SUPABASE_URL`, `VITE_SUPABASE_ANON_KEY`. Android reads company keys from `Secrets.kt` / `local.properties` (machine-local, never committed).

## Version / release

Bump together: `package.json`, `src-tauri/Cargo.toml`, `src-tauri/tauri.conf.json`, and website download filenames / `website/updates/latest.json`.

### Android beta versioning (current track)

We ship **Android beta** builds (sideload / website APK), not the Play Store yet.

| Track | Scheme | Notes |
|-------|--------|-------|
| **Beta (now)** | `0.x.y-beta` up to **`5.0-beta`** | `versionName` includes `-beta`. Bump `versionCode` on every ship (currently 112 / 0.6.24-beta). |
| **Full / store (later)** | Restart at **`0.1`** | After the last **5.0 beta**, the first public store release is **0.1** (no `-beta`). |

**Agent reminder:** When Android `versionName` reaches **`5.0-beta`** (or you are about to ship past it), **stop and remind Paul** to plan the store release starting at **0.1**.

The Android download on the site comes from the release uploaded to the update server, so its version always matches.

**Auto-release:** Pushes to `master` that change the app (`src/`, `src-tauri/`, package manifests, or the release workflow) run `.github/workflows/release.yml`: patch bump via `scripts/bump-patch-version.mjs`, commit with `[skip ci]`, then build and publish a GitHub Release + signed updater `latest.json`. Manual `vX.Y.Z` tags and **workflow_dispatch** still work. Needs Actions billing + `TAURI_SIGNING_PRIVATE_KEY`.

## Do not

- Force-push `main`/`master` or skip hooks
- Install an older Android build over a newer one, or build Android from the old lineage
- Add drive-by refactors unrelated to the task
- Write exploits / attack tooling
- Enable `numerals=true`, auto-learning, or paste-then-replace
- Play a sound or haptic when the app merely opens

## Owner notes

- Owner email for free plan privileges: `pauldimov5@gmail.com` (`src/lib/planAccess.ts`)
- Default Windows hotkey: Ctrl+Win; macOS/Linux: Ctrl+Shift+Space
