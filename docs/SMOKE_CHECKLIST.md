# MaxSpeech — Mac & Linux smoke checklist

Use after installing a CI or release build. Default hotkey on Mac/Linux is **Ctrl + Shift + Space** (hold to dictate, release to insert). Windows keeps **Ctrl + Win**.

## Shared

- [ ] App launches and shows the shell (Home / Settings)
- [ ] Sign in / create account works
- [ ] Tray icon appears; quit from tray works
- [ ] Overlay bar appears while dictating
- [ ] Mic list populates; Test mic succeeds
- [ ] Hold hotkey → speak → release inserts text into another app
- [ ] Remake works for a recent dictation that still has a recording
- [ ] History shows newest 10 and loads more on scroll
- [ ] Autostart toggle persists across restart

## macOS

- [ ] The .dmg opens, and the app starts after **Open Anyway** (System Settings > Privacy & Security)
- [ ] First setup asks for the microphone, and shows the paste permission until it is on
- [ ] The pill appears bottom center above the Dock, see-through around it, on a second screen and over a full-screen app
- [ ] Text lands in TextEdit, Notes and a browser, also with a Russian keyboard active
- [ ] In toggle mode the ✗ and ✓ on the pill work, and the text goes to the app that was in front
- [ ] Ctrl+Shift+E enhances selected text
- [ ] History shows the right app name (Mail, not "MaxSpeech")
- [ ] The window has the red, yellow and green buttons, not covering the logo; closing it keeps the menu bar icon and removes the Dock icon
- [ ] Clicking the app in Finder or the menu bar opens the window again; Cmd+Q quits
- [ ] Maximus Fast Speech downloads and works with Wi-Fi off
- [ ] Settings > Check for updates says it is up to date

## Linux

- [ ] AppImage runs (`chmod +x` then execute) or `.deb` installs cleanly
- [ ] Under **X11**: global hotkey + paste into gedit/Kate works
- [ ] Under **Wayland**: note limits — global inject/hotkey/foreground app may fail; document what works
- [ ] ALSA/PipeWire mic enumeration works
- [ ] Secret Service (GNOME Keyring / KWallet) available for saved credentials

## Known limits

- Modifier-only hotkeys (Ctrl+Win) are Windows-only.
- Wayland often blocks global key injection without compositor portals.
- macOS has no Apple Developer ID yet, so it blocks the first start (see MACOS.md).
