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
src/locales/             App texts, one JSON per language, read by the UI (src/lib/i18n.ts) and Rust (src-tauri/src/i18n.rs)
src-tauri/src/           Rust: main, hotkey, audio, pipeline, store, stt, …
src-tauri/src/profiles/  App-tone preset seeds
android/                 Android app (see "Android source of truth")
shared/dictation/        Prompts, rules, keyterms shared by desktop AND Android (Android bundles it as assets)
website/                 Static marketing site + downloads/ + updates/latest.json
docs/                    Smoke / Linux notes
scripts/                 build-installer.ps1, bump-patch-version.mjs, …
src-tauri/icons/logo.svg Logo master ("Orbit"; options in docs/logo-concepts.html). Regenerate: `npx tauri icon src-tauri/icons/logo.svg -o <tmp>`, copy 32x32/128x128/128x128@2x/icon.png/icon.ico, plus 128 and 256 PNGs to public/logo.png, logo@2x.png. Animated in-app version: src/components/BrandMark.tsx. `logo-small.svg` (bold mic, no orbit) is for anything ≤40 px: website/logo*.png. `logo-android-foreground.svg` feeds the Android adaptive launcher icon (android-newest worktree mipmaps; legacy square = logo.svg, round = circle crop)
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
- Check crashes with `adb logcat -b crash`, and read `dumpsys activity services com.maxspeech.android` to see whether `OverlayService` and the accessibility service are live.

## Transcription rules (desktop AND Android — keep them identical)

1. **Deepgram Nova-3 with `numerals=false`.** Spoken numbers stay words ("one", "two", "seven"). Never turn on `numerals=true`.
1a. **Language:** one picked language streams with its own Nova-3 model; two or more use `language=multi` plus a `language_hint` per pick (desktop `deepgram::resolve_language`/`language_hints`, Android `SttLanguages.resolve`). Unhinted multi picks from 55 languages (German came back as Norwegian). Free plan stays single-language. 53 languages can be picked; `src/lib/sttLanguages.ts`, `deepgram.rs ALLOWED_CODES` (a test compares them) and Android `SttLanguages.kt` stay in step. If `multi` still returns mostly a script none of the picks use (quiet English typed as Persian), the clip is re-transcribed in the primary language (`deepgram::off_language` / `SttLanguages.offLanguage`).
1b. **On-device speech (offline):** Parakeet TDT 0.6B v3 int8 through sherpa-onnx 2.0.3 (English + 24 European languages; `local_models::LANGUAGES` / `LocalModels.LANGUAGES`). Used when "Use local model" is on, or automatically when the cloud is unreachable (desktop: cloud batch retry fails; Android: no validated network at start, or batch `Unreachable`). On-device takes skip the cloud AI pass: built-in cleanup + dictionary/snippets/style only. Desktop links the sherpa import libs in `src-tauri/vendor/sherpa-onnx` (`.cargo/config.toml` sets `SHERPA_ONNX_LIB_DIR`) and delay-loads the DLLs (`build.rs`); the DLL tarball downloads with the model and is unpacked by System32 `tar.exe` into `models/engine`, then `LoadLibraryW` by full path (System32 has its own onnxruntime.dll). Android uses the static-onnxruntime AAR in `android/app/libs`, abiFilters arm64-v8a + x86_64. Measured: i7-10610U 9.1 s clip in 1.3 s (load 4 s); emulator x86_64 4 cores 3.7 s (load 10.6 s, ~940 MB PSS). Rejected: Whisper small (real-time on the laptop) and a local Qwen3.5-0.8B cleanup (dropped words, ignored self-corrections, ~2.6 s). Real-model tests: desktop `cargo test --release local_stt -- --ignored` with MAXSPEECH_TEST_MODELS/ENGINE/WAV; Android `LocalSpeechDeviceTest` (debug build, models pushed with run-as).
2. **Faithful dictation.** Fix ASR mistakes only when the intended word is clear; keep the speaker's own words, slang and voice; remove fillers, stutters and apply spoken self-corrections; never add, summarize, translate, or answer the text. Never emit profanity from a clean near-homophone.
2a. **Brand names:** `faithful::fix_brands` turns cloud/clawed/claud heard for "Claude" into "Claude" / "Claude Code" (only next to a Claude product word or Anthropic, so real clouds stay). It runs on every path: `fix_slang` before cleanup and `scrub_profanity` on every final text, so on-device and cloud takes both get it. Never boost "cloud" as a Deepgram keyterm. Start latency is logged as `Start timing:` lines (overlay, mic open, first audio).
3. **Casual number style:** zero–twenty as words; digits for times, codes, versions, prices and numbers above twenty (prompt rule 7).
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
3. **Maximus Fast Speech (paid):** the on-device engine is sold as **"Maximus Fast Speech"**, included in every paid plan, not Free (`Store::fast_speech_allowed`; owner always allowed). Never name the underlying model (Parakeet) in the UI, plan page or website. Free users get cloud dictation only (2 min/24 h). The desktop **Continue locally** button was removed; a stored `local@maxspeech.app` session (`Store::is_local_account`) never touches company cloud keys and needs a paid plan plus the downloaded model, else a notification. The newest Android requires cloud sign-in (Android Fast Speech gating still to do).
4. **App tones:** Style profiles match foreground exe + optional window title; title-specific rules beat bare-exe. Seed is insert-if-missing (never overwrite user tone/enabled).
5. **Hotkeys (Windows):** Low-level hook for modifier combos like Ctrl+Win; ignore injected keys; keep modifiers reconciled so Ctrl does not get stuck.
6. **Mic:** Fuzzy device name matching; Bluetooth-friendly tests; live level events.
7. **Updates:** Installed apps read our own server, https://maxspeech.maximus-dev.com (repo `maxspeech-site`, runbook in its AGENTS.md). Desktop: Tauri updater endpoint `/api/update` (30 min checks + banner in `Shell.tsx`, below the title bar); `win_update::install_update` downloads, the plugin verifies the signature (key `src-tauri/keys/maxspeech.key`, gitignored, no password), then the reinstaller swaps the app. Never add an unsigned fallback. Android: `data/Updater.kt` + `ui/UpdateBar.kt` use `/api/releases` and `/download/android`.
8. **Secrets:** Never commit `.env`, signing private keys, or API keys. `.env.example` is the template; add any new env key there.
9. **No user API keys in product UI:** MaxSpeech is a paid SaaS. Do **not** expose Deepgram/LLM key fields in Settings on Android or desktop. Speech/enhance use **Maximus Dev company keys** only. Free tier shows a persistent **Upgrade now** banner at the top of every main page.
10. **Free plan:** 2 minutes of recording every rolling 24 hours. Paid tiers keep weekly word caps.
11. **About / privacy copy:** Say we use Maximus Dev company API keys for speech models, and that user content is **not** used for training.
12. **UI:** Desktop: the turquoise look with orange as the second accent, on black, gray or light. The selected row (sidebar, option lists) and the loading line at the top have a turquoise-to-orange gradient; keep it. Buttons, switches and toasts are flat. Paul saw a blue, white and glass redesign in 0.5.46 and asked for the old look back, so do not restyle it without his yes. Android: dark, zinc-900 base with cyan/blue accents; flat, no heavy chrome. Touch-friendly (apps are used on a phone in the field).
13. **Typing autocorrect (desktop, `src-tauri/src/autocorrect/`):** A typing-only path, off by default, exempt from the "paste once" rule because it edits what the user typed, never dictated text (dictation resets it via `note_external_edit`). Local only: no LLM, no keys, no persistence or logging of typed text. Never writes the dictionary (use the `autocorrect_ignore` table). Must skip password fields, higher-privilege windows and the exclusion list; Backspace right after a fix undoes it. Auto-fix precision gate is 99.5% on `cargo test --release --bin maxspeech autocorrect::eval -- --nocapture`; `shared/dictation/autocorrect_golden.json` must stay green.
14. **Overlay window (desktop):** The idle pill stays "shown" off-screen for instant starts, so it must keep `WS_EX_TOOLWINDOW` (set in `overlay_win::set_click_through`) or it appears in screen-share pickers and Alt+Tab.
15. **Cleanup strength:** `cleanup_level` setting (light / medium / high, default medium) adds one "Strength:" line to the cleanup prompt (`tone.rs level_line`); keep the text identical to Android `AgentEnhanceClient.levelLine`.
17. **Hotkey taps (desktop, `hotkey.rs` `TapState`):** In hold mode a hold under 250 ms is a tap and waits 300 ms for a second tap; a second tap locks hands-free (pill gets ✗ / ✓, next tap stops). A re-press under 60 ms after a release is a re-grip, never a lock; LL-hook releases debounce 40 ms. Swallowed Win/Z with no auto-repeat for 1.2 s counts as released (missed key-up), and paste lifts a still-held Win so Ctrl+V can't become Win+Ctrl+V. Every tap decision is logged (`Hotkey down/up ->`). Pasted text never keeps "..." (`faithful::tidy_dots`). Esc is registered only while recording and cancels the take. Optional mouse trigger (`mouse_hotkey`: middle / x1 / x2) via a WH_MOUSE_LL hook, off by default. Wall-clock cap is 20 minutes with a 1-minute warning (Free still stops at its daily quota).
18. **Voice transforms:** Exact whole-utterance phrases only (`commands.rs TRANSFORMS` = Android `VoiceCommands.TRANSFORMS`), plus "translate to <1-3 words>" and "rewrite as <≤12 words>". Never prefix-match ordinary imperatives.
19. **Clipboard:** Default leaves the dictation on the clipboard. `restore_clipboard` (off by default) puts the previous text back 1.5 s later only if the clipboard still holds the dictation. Tray has "Copy last transcript" for missed pastes.
16. **Silent mic:** `audio.rs` notifies "No sound from your microphone" when the raw input stays under ~-66 dBFS for 2.5 s of a take. Slang fixes ("low key"/"Loki" -> "lowkey") live in `faithful::fix_slang`.
20. **App language (desktop):** 20 languages, same list as Android `AppLocale.ALL`; setting `ui_language` (empty = same as Windows), per device, never cloud-synced. No text goes straight into the code: add the key to **every** file in `src/locales/` and use `t("key")` (UI) or `i18n::t` (notifications, tray). `cargo test every_language` fails when a language misses a key or a `{1}` placeholder. Reuse the Android wording when the meaning is the same. Voice-command phrases stay English. Arabic mirrors the layout, so use logical CSS (`inline-start`, `ms-`/`me-`), never left/right.
23. **Voice level:** One leveler (desktop `src-tauri/src/leveler.rs`, Android `VoiceLeveler.kt`; same constants, mirrored tests: change both) feeds the cloud models, the saved recording, the bars and every voice check. The on-device model gets the same stretch of the untouched mic (`raw_pcm` / `rawCapture`, same sample positions): any gain costs it words (8.7% word errors leveled, 6.2% untouched). It holds the voice at about -20 dBFS at any distance. Never mute quiet audio: the old near-field gate zeroed far speech and quadrupled the word errors. `has_voice`, `next_cut` and Android `heardVoice` expect leveled audio. The desktop mic keeps a 2 s buffer and a time-critical thread, because a busy CPU used to drop seconds of a take. Digital zeros are not a quiet room: the noise floor skips them, and the last take's room counts for the first 0.5 s, because a take can open mid-word.
24. **First words (Windows):** Intel laptop mics swallow the first 500 ms each time they are opened, plus 0.1-0.4 s to open, and losing half a second takes a short sentence from 5% to 31% word errors. `audio.rs` keeps such a mic (100 ms+ of zeros at the start of a take) open but stopped between takes: Windows sends it nothing while it is stopped, and the next take is live in about 20 ms. Never leave it running between takes, and never let it send sound before the user asks to dictate. The Windows app also opens it ahead, stopped, when it starts and when the picked mic changes (`AudioCapture::prepare`), so the first take is as quick as the rest; Windows shows no mic use for it. Any other mic is closed after each take. The pill shows "listening" only once real sound arrives.
21. **Settings menus (desktop):** `SettingsPage.tsx` is the main menu and slides to one page per topic (`src/windows/pages/settings/`), grouped like Android's `SettingsScreen.kt`. All motion uses the one curve `--ms-ease`: no bounce, and it is off under reduced motion. Never put a transform on `<main>`: it traps fixed dialogs.
25. **Finish speed (desktop, on-device):** `decode_while_talking` decodes pieces of 5-9 s while the user still talks, and decodes the rest ahead at every pause and at the key press, so after the key only words nobody has decoded yet cost time. Parakeet now and then skips part of a piece, or all of it: `decode_piece` finds voice that got no words and tries again, first with 60 ms of silence in front, then from right before the voice (that repaired 73 of 75 such pieces from real takes). MaxSpeech runs above normal priority during a take (`go_first.rs`). Measured on ten real takes: 1177 ms to 520 ms from key to text. The log line `Finish timing:` says whether the end was decoded ahead. There is no live transcript on the pill, so there is no switch for one.
26. **Names (desktop):** `pipeline/names.rs` puts dictionary names back where English speech heard something close ("graphana" to "Grafana"); for Deepgram the dictionary also goes along as keyterms, in dictations and in the Transcriber. Everyday words are never changed: check with `NAMES_ALL_PAIRS=1 cargo test names::`. "Read names on screen" (`names_on_screen`, off by default, Windows) also takes names from the text around the cursor (`field.rs`): in memory for that take only, never a password field, a password manager or a program Windows won't name (asked of the field itself, not of the app that was in front at the key press). The AI cleanup runs in the cloud, so it gets the text without those names (`for_cloud`) and they are put back in its reply. The finished text is then a dictation like any other, spelling included: it is in the history, which can sync, and goes to the AI when the user asks to change it ("make it formal"). The switch says so.
27. **Saved corrections (desktop):** "Save my corrections" (`keep_corrections`, off by default) keeps what the user changed after a dictation, on Home or in the field it was pasted into, with the recording, in `<data>/corrections` (newest 300). A test set, not learning: it never touches the dictionary, is never synced or uploaded, and goes when the dictation is deleted. Saving and deleting share a lock (`TURN`), because a field can still be watched when its dictation is deleted; never take it while holding the database. Score it with `cargo test --release score_saved -- --ignored --nocapture`.
28. **Opening the window (Windows):** WebView2 gives a hidden page the lowest priority, and ours loads while hidden: on a busy PC the window took 5 to 40 s. `main.rs` turns that off with `--disable-renderer-backgrounding`. Home is part of the main bundle, the other pages load once the window is idle, and the pill and the speech model wait until the window is on screen. The log line `Menu timing:` says how long it took. Test it with every CPU core busy, not on a quiet PC.
29. **Test copies (desktop):** set `MAXSPEECH_DATA_DIR` to a scratch folder before starting a second copy, or it uses the real history. (Windows ignores a changed APPDATA.)
22. **Ask before deleting (desktop):** Every delete, remove, log out and the Fast Speech download opens `ConfirmModal` first. Android does the same with `ConfirmDialog`.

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

Bump together: `package.json`, `src-tauri/Cargo.toml`, `src-tauri/tauri.conf.json`.

### Android beta versioning (current track)

We ship **Android beta** builds (sideload / website APK), not the Play Store yet.

| Track | Scheme | Notes |
|-------|--------|-------|
| **Beta (now)** | `0.x.y-beta` up to **`5.0-beta`** | `versionName` includes `-beta`. Bump `versionCode` on every ship (currently 82 / 0.5.5-beta). |
| **Full / store (later)** | Restart at **`0.1`** | After the last **5.0 beta**, the first public store release is **0.1** (no `-beta`). |

**Agent reminder:** When Android `versionName` reaches **`5.0-beta`** (or you are about to ship past it), **stop and remind Paul** to plan the store release starting at **0.1**.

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
