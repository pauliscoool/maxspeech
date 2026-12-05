use std::sync::Mutex;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Manager};
use tauri_plugin_global_shortcut::{GlobalShortcutExt, Shortcut, ShortcutState};

use crate::pipeline;
use crate::store::Store;

#[cfg(windows)]
const DEFAULT_HOTKEY: &str = "ctrl+super";
#[cfg(not(windows))]
const DEFAULT_HOTKEY: &str = "ctrl+shift+space";
const DEFAULT_MODE: &str = "hold"; // "hold" | "toggle"
const ENHANCER_HOTKEY: &str = "ctrl+shift+e";

static CURRENT_HOTKEY: Mutex<Option<String>> = Mutex::new(None);
static USING_MODIFIER_HOOK: Mutex<bool> = Mutex::new(false);

pub fn register_hotkeys(app: &AppHandle) {
    let store = app.state::<Store>();
    let mut shortcut_str = store
        .get_setting("hotkey")
        .ok()
        .flatten()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| DEFAULT_HOTKEY.to_string());
    let mode = store
        .get_setting("hotkey_mode")
        .ok()
        .flatten()
        .unwrap_or_else(|| DEFAULT_MODE.to_string());

    // Migrate blocked / unsupported modifier-only combos so boot always arms a
    // working shortcut instead of a silent no-op (Ctrl+Win on Windows only;
    // ctrl+shift+space elsewhere).
    if let Ok(normalized) = normalize_hotkey(&shortcut_str) {
        #[cfg(windows)]
        let unsupported_mod_only =
            is_modifier_only(&normalized) && !is_supported_modifier_only(&normalized);
        #[cfg(not(windows))]
        let unsupported_mod_only = is_modifier_only(&normalized);
        if is_blocked_combo(&normalized) || unsupported_mod_only {
            log::warn!("Migrating unsupported hotkey '{normalized}' → '{DEFAULT_HOTKEY}'");
            shortcut_str = DEFAULT_HOTKEY.to_string();
            let _ = store.set_setting("hotkey", DEFAULT_HOTKEY);
        }
    }

    if let Err(e) = register_shortcut(app, &shortcut_str, &mode) {
        log::error!("Failed to register hotkey '{shortcut_str}': {e}");
        // Fall back to default
        if shortcut_str != DEFAULT_HOTKEY {
            let _ = register_shortcut(app, DEFAULT_HOTKEY, &mode);
        }
    }

    register_enhancer_hotkey(app);
    #[cfg(windows)]
    mouse_hook::apply(app);
}

/// Ctrl+Shift+E opens the enhance-selection widget. Plain RegisterHotKey is
/// enough here: it swallows the E and fires once on press.
fn register_enhancer_hotkey(app: &AppHandle) {
    let shortcut: Shortcut = match ENHANCER_HOTKEY.parse() {
        Ok(s) => s,
        Err(e) => {
            log::error!("Invalid enhancer hotkey '{ENHANCER_HOTKEY}': {e}");
            return;
        }
    };
    if app.global_shortcut().is_registered(shortcut) {
        return;
    }
    let result = app
        .global_shortcut()
        .on_shortcut(shortcut, move |app, _shortcut, event| {
            if event.state == ShortcutState::Pressed {
                crate::enhancer::trigger(app);
            }
        });
    if let Err(e) = result {
        log::error!("Failed to register enhancer hotkey '{ENHANCER_HOTKEY}': {e}");
    }
}

fn register_shortcut(app: &AppHandle, shortcut_str: &str, mode: &str) -> Result<(), String> {
    let cleaned = normalize_hotkey(shortcut_str)?;

    // Clear previous registration (plugin shortcut and/or modifier hook).
    unregister_current(app);

    // Windows LL hook: Ctrl+Win (modifier-only) and Ctrl+Shift+Z (must swallow Z
    // so editors never see Ctrl+Z undo / Ctrl+Shift+Z redo while dictating).
    #[cfg(windows)]
    if uses_windows_ll_hook(&cleaned) {
        win_mod_hook::install(app, &cleaned, mode)?;
        *USING_MODIFIER_HOOK.lock().unwrap() = true;
        *CURRENT_HOTKEY.lock().unwrap() = Some(cleaned.clone());
        log::info!("Hotkey registered via LL hook: {cleaned} (mode={mode})");
        return Ok(());
    }

    if is_modifier_only(&cleaned) {
        if !is_supported_modifier_only(&cleaned) {
            return Err(format!("Unsupported modifier-only hotkey '{cleaned}'"));
        }
        #[cfg(not(windows))]
        {
            return Err(format!(
                "modifier-only hotkey '{cleaned}' is only supported on Windows"
            ));
        }
        #[cfg(windows)]
        {
            return Err(format!("Unsupported modifier-only hotkey '{cleaned}'"));
        }
    }

    let shortcut: Shortcut = cleaned
        .parse()
        .map_err(|e| format!("Invalid shortcut '{cleaned}': {e}"))?;

    let handle = app.clone();
    let mode_owned = mode.to_string();

    app.global_shortcut()
        .on_shortcut(shortcut, move |_app, _shortcut, event| {
            let mode_now = handle
                .try_state::<Store>()
                .and_then(|s| s.get_setting("hotkey_mode").ok().flatten())
                .unwrap_or_else(|| mode_owned.clone());

            match event.state {
                ShortcutState::Pressed => on_press(&handle, &mode_now),
                ShortcutState::Released => on_release(&handle, &mode_now),
            }
        })
        .map_err(|e| e.to_string())?;

    *USING_MODIFIER_HOOK.lock().unwrap() = false;
    *CURRENT_HOTKEY.lock().unwrap() = Some(cleaned.clone());
    log::info!("Hotkey registered: {cleaned} (mode={mode})");
    Ok(())
}

/// A hold shorter than this is a tap (anything longer is push-to-talk and stops on release).
const TAP_MAX_HOLD: Duration = Duration::from_millis(250);
/// After a tap, wait this long for a second tap before stopping.
const TAP_WINDOW: Duration = Duration::from_millis(300);
/// A re-press sooner than this after a release is a finger re-grip or key bounce, not a
/// deliberate second tap: keep holding instead of locking hands-free.
const REGRIP_GAP: Duration = Duration::from_millis(60);

/// Hold-mode taps: hold = push-to-talk; double-tap = hands-free (tap again to stop).
#[derive(Default)]
struct TapState {
    pressed_at: Option<Instant>,
    released_at: Option<Instant>,
    /// A quick tap left the session running while we wait for a possible second tap.
    pending: bool,
    locked: bool,
    gen: u64,
}

#[derive(Debug, PartialEq)]
enum TapAction {
    Start,
    Stop,
    Lock,
    StopAfterWait(u64),
    Nothing,
}

impl TapState {
    fn down(&mut self, now: Instant, active: bool) -> TapAction {
        if self.locked {
            self.locked = false;
            if active {
                self.pressed_at = None;
                return TapAction::Stop;
            }
        }
        if active {
            // Key auto-repeat re-sends Pressed while held; only a second tap locks.
            if !self.pending {
                return TapAction::Nothing;
            }
            self.pending = false;
            self.gen += 1;
            if self.released_at.is_some_and(|r| now.duration_since(r) < REGRIP_GAP) {
                self.pressed_at = Some(now);
                return TapAction::Nothing;
            }
            self.locked = true;
            return TapAction::Lock;
        }
        self.pending = false;
        self.pressed_at = Some(now);
        TapAction::Start
    }

    fn up(&mut self, now: Instant) -> TapAction {
        if self.locked {
            return TapAction::Nothing;
        }
        let Some(t) = self.pressed_at.take() else {
            return TapAction::Nothing;
        };
        self.released_at = Some(now);
        if now.duration_since(t) < TAP_MAX_HOLD {
            self.pending = true;
            self.gen += 1;
            TapAction::StopAfterWait(self.gen)
        } else {
            TapAction::Stop
        }
    }

    fn wait_over(&mut self, gen: u64) -> bool {
        let fire = self.pending && self.gen == gen;
        if fire {
            self.pending = false;
        }
        fire
    }
}

static TAPS: Mutex<TapState> = Mutex::new(TapState {
    pressed_at: None,
    released_at: None,
    pending: false,
    locked: false,
    gen: 0,
});

fn is_active(app: &AppHandle) -> bool {
    *app.state::<pipeline::PipelineState>().active.lock().unwrap()
}

/// Hotkey down, from the plugin shortcut, the Windows LL hook or a mouse button.
pub(crate) fn on_press(app: &AppHandle, mode: &str) {
    if mode == "toggle" {
        if is_active(app) {
            pipeline::stop_dictation(app);
        } else {
            pipeline::start_dictation(app);
        }
        return;
    }
    let active = is_active(app);
    let action = TAPS.lock().unwrap().down(Instant::now(), active);
    log::info!("Hotkey down (active={active}) -> {action:?}");
    match action {
        TapAction::Start => pipeline::start_dictation(app),
        TapAction::Stop => pipeline::stop_dictation(app),
        TapAction::Lock => pipeline::enter_hands_free(app),
        _ => {}
    }
}

pub(crate) fn on_release(app: &AppHandle, mode: &str) {
    if mode == "toggle" {
        return;
    }
    let action = TAPS.lock().unwrap().up(Instant::now());
    log::info!("Hotkey up -> {action:?}");
    match action {
        TapAction::Stop => pipeline::stop_dictation(app),
        TapAction::StopAfterWait(gen) => {
            let app = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(TAP_WINDOW);
                if TAPS.lock().unwrap().wait_over(gen) {
                    pipeline::stop_dictation(&app);
                }
            });
        }
        _ => {}
    }
}

static ESC_ARMED: Mutex<bool> = Mutex::new(false);

/// While recording, Esc throws the take away (hands-free and toggle have no key to release).
/// Runs off the caller thread: registering hops to the main thread, which may be the caller.
pub fn arm_escape(app: &AppHandle) {
    let app = app.clone();
    std::thread::spawn(move || {
        arm_escape_now(&app);
        // The take may have ended while we registered; never leave Esc swallowed when idle.
        if !is_active(&app) {
            disarm_escape(&app);
        }
    });
}

fn arm_escape_now(app: &AppHandle) {
    let mut armed = ESC_ARMED.lock().unwrap();
    if *armed {
        return;
    }
    let Ok(esc) = "Escape".parse::<Shortcut>() else { return };
    let result = app.global_shortcut().on_shortcut(esc, |app, _sc, event| {
        if event.state != ShortcutState::Pressed {
            return;
        }
        let app = app.clone();
        std::thread::spawn(move || {
            if is_active(&app) {
                log::info!("Esc pressed — cancelling dictation");
                pipeline::cancel_dictation(&app);
            } else {
                disarm_escape(&app);
            }
        });
    });
    match result {
        Ok(()) => *armed = true,
        Err(e) => log::warn!("Could not arm Esc cancel: {e}"),
    }
}

pub fn disarm_escape(app: &AppHandle) {
    let mut armed = ESC_ARMED.lock().unwrap();
    if !*armed {
        return;
    }
    if let Ok(esc) = "Escape".parse::<Shortcut>() {
        let _ = app.global_shortcut().unregister(esc);
    }
    *armed = false;
}

fn unregister_current(app: &AppHandle) {
    if let Some(prev) = CURRENT_HOTKEY.lock().unwrap().take() {
        if let Ok(prev_sc) = prev.parse::<Shortcut>() {
            let _ = app.global_shortcut().unregister(prev_sc);
        }
    }
    if *USING_MODIFIER_HOOK.lock().unwrap() {
        #[cfg(windows)]
        win_mod_hook::uninstall();
        *USING_MODIFIER_HOOK.lock().unwrap() = false;
    }
}

pub fn set_hotkey(app: &AppHandle, shortcut_str: &str) -> Result<(), String> {
    let cleaned = normalize_hotkey(shortcut_str)?;
    if cleaned.is_empty() {
        return Err("Hotkey cannot be empty".into());
    }
    if is_blocked_combo(&cleaned) {
        return Err("That hotkey combo is not supported. Try Ctrl+Win or Ctrl+Shift+Z.".into());
    }
    // Validate: Windows LL-hook combos, other modifier-only, or standard Shortcut.
    #[cfg(windows)]
    if uses_windows_ll_hook(&cleaned) {
        // ok
    } else if is_modifier_only(&cleaned) {
        if !is_supported_modifier_only(&cleaned) {
            return Err(format!("Unsupported modifier-only hotkey '{cleaned}'"));
        }
    } else {
        let _: Shortcut = cleaned
            .parse()
            .map_err(|e| format!("Invalid shortcut: {e}"))?;
    }
    #[cfg(not(windows))]
    if is_modifier_only(&cleaned) {
        return Err(format!(
            "modifier-only hotkey '{cleaned}' is only supported on Windows"
        ));
    } else {
        let _: Shortcut = cleaned
            .parse()
            .map_err(|e| format!("Invalid shortcut: {e}"))?;
    }

    let store = app.state::<Store>();
    store
        .set_setting("hotkey", &cleaned)
        .map_err(|e| e.to_string())?;

    let mode = store
        .get_setting("hotkey_mode")
        .ok()
        .flatten()
        .unwrap_or_else(|| DEFAULT_MODE.to_string());

    register_shortcut(app, &cleaned, &mode)
}

pub fn set_hotkey_mode(app: &AppHandle, mode: &str) -> Result<(), String> {
    let mode = match mode {
        "toggle" => "toggle",
        _ => "hold",
    };
    let store = app.state::<Store>();
    store
        .set_setting("hotkey_mode", mode)
        .map_err(|e| e.to_string())?;

    let shortcut = store
        .get_setting("hotkey")
        .ok()
        .flatten()
        .unwrap_or_else(|| DEFAULT_HOTKEY.to_string());

    register_shortcut(app, &shortcut, mode)
}

pub fn get_hotkey(app: &AppHandle) -> String {
    app.state::<Store>()
        .get_setting("hotkey")
        .ok()
        .flatten()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| DEFAULT_HOTKEY.to_string())
}

pub fn get_hotkey_mode(app: &AppHandle) -> String {
    app.state::<Store>()
        .get_setting("hotkey_mode")
        .ok()
        .flatten()
        .unwrap_or_else(|| DEFAULT_MODE.to_string())
}

fn normalize_hotkey(raw: &str) -> Result<String, String> {
    let mut mods = Vec::new();
    let mut key: Option<String> = None;

    for raw_tok in raw.split('+') {
        let t = raw_tok.trim().to_lowercase();
        if t.is_empty() {
            continue;
        }
        match t.as_str() {
            "control" | "ctrl" => {
                if !mods.iter().any(|m: &String| m == "ctrl") {
                    mods.push("ctrl".into());
                }
            }
            "alt" | "option" => {
                if !mods.iter().any(|m: &String| m == "alt") {
                    mods.push("alt".into());
                }
            }
            "shift" => {
                if !mods.iter().any(|m: &String| m == "shift") {
                    mods.push("shift".into());
                }
            }
            "super" | "meta" | "cmd" | "command" | "win" | "windows" => {
                if !mods.iter().any(|m: &String| m == "super") {
                    mods.push("super".into());
                }
            }
            other => {
                if key.is_some() {
                    return Err(format!("Invalid hotkey '{raw}': multiple keys"));
                }
                key = Some(other.to_string());
            }
        }
    }

    // Stable modifier order for comparisons / storage
    let order = ["ctrl", "alt", "shift", "super"];
    mods.sort_by_key(|m| order.iter().position(|o| o == m).unwrap_or(99));

    let mut parts = mods;
    if let Some(k) = key {
        parts.push(k);
    }
    if parts.is_empty() {
        return Err("Hotkey cannot be empty".into());
    }
    Ok(parts.join("+"))
}

fn is_modifier_only(s: &str) -> bool {
    !s.split('+').any(|t| {
        let t = t.trim().to_lowercase();
        !matches!(
            t.as_str(),
            "ctrl"
                | "control"
                | "alt"
                | "option"
                | "shift"
                | "super"
                | "meta"
                | "cmd"
                | "command"
                | "win"
                | "windows"
        )
    }) && s.contains('+')
}

fn is_supported_modifier_only(s: &str) -> bool {
    // Ctrl+Win is the only modifier-only combo we hook.
    s == "ctrl+super"
}

/// Combos that must use WH_KEYBOARD_LL on Windows (eat keys / reliable hold).
#[cfg(windows)]
fn uses_windows_ll_hook(s: &str) -> bool {
    s == "ctrl+super" || s == "ctrl+shift+z"
}

fn is_blocked_combo(s: &str) -> bool {
    // Ctrl+Alt alone is removed as an option (conflicts / unused).
    s == "ctrl+alt" || s == "alt+ctrl"
}

/// Windows low-level keyboard hook for combos that need key swallowing:
/// - Ctrl+Win: RegisterHotKey cannot bind modifier-only shortcuts
/// - Ctrl+Shift+Z: must eat Z so editors never see Ctrl+Z (undo) on Shift release
#[cfg(windows)]
mod win_mod_hook {
    use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
    use std::sync::Mutex;
    use std::thread::{self, JoinHandle};
    use std::time::Duration;

    use tauri::{AppHandle, Manager};
    use windows::Win32::Foundation::{LPARAM, LRESULT, WPARAM};
    use windows::Win32::UI::Input::KeyboardAndMouse::{
        GetAsyncKeyState, SendInput, INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_KEYUP,
        VIRTUAL_KEY, VK_CONTROL, VK_LCONTROL, VK_LSHIFT, VK_LWIN, VK_RCONTROL, VK_RSHIFT, VK_RWIN,
        VK_SHIFT,
    };
    use windows::Win32::UI::WindowsAndMessaging::{
        CallNextHookEx, DispatchMessageW, GetMessageW, PostThreadMessageW, SetWindowsHookExW,
        TranslateMessage, UnhookWindowsHookEx, KBDLLHOOKSTRUCT, LLKHF_INJECTED, MSG, WH_KEYBOARD_LL,
        WM_KEYDOWN, WM_KEYUP, WM_QUIT, WM_SYSKEYDOWN, WM_SYSKEYUP,
    };

    use crate::store::Store;

    /// Dummy VK used to cancel the pending Start-menu action when Win was pressed
    /// before Ctrl (we must not eat Win-up unless we ate Win-down).
    const VK_DISARM: u16 = 0xE8;
    const VK_Z: u32 = 0x5A;

    #[derive(Clone, Copy, PartialEq, Eq)]
    enum ComboKind {
        CtrlWin,
        CtrlShiftZ,
    }

    struct HookThread {
        thread_id: u32,
        join: Option<JoinHandle<()>>,
    }

    static HOOK_THREAD: Mutex<Option<HookThread>> = Mutex::new(None);
    static APP: Mutex<Option<AppHandle>> = Mutex::new(None);
    static MODE: Mutex<String> = Mutex::new(String::new());
    static KIND: Mutex<ComboKind> = Mutex::new(ComboKind::CtrlWin);
    static COMBO_ACTIVE: AtomicBool = AtomicBool::new(false);
    /// True only if we swallowed the matching Win KEYDOWN — then we must eat KEYUP.
    static ATE_WIN_DOWN: AtomicBool = AtomicBool::new(false);
    /// True only if we swallowed Z — keep eating until Z-up so a lone Z never lands.
    static ATE_Z_DOWN: AtomicBool = AtomicBool::new(false);
    static CTRL_DOWN: AtomicBool = AtomicBool::new(false);
    static WIN_DOWN: AtomicBool = AtomicBool::new(false);
    static SHIFT_DOWN: AtomicBool = AtomicBool::new(false);
    static Z_DOWN: AtomicBool = AtomicBool::new(false);
    /// Bumped on every edge so stale debounce workers bail out.
    static EDGE_GEN: AtomicU64 = AtomicU64::new(0);
    /// Watchdog thread polls OS modifiers while the LL hook is installed.
    static HEAL_STOP: AtomicBool = AtomicBool::new(false);
    /// Last swallowed Win/Z keydown (incl. auto-repeat), ms since `clock()` started.
    static LAST_EATEN_MS: AtomicU64 = AtomicU64::new(0);
    /// A held key auto-repeats keydown (default ~33 ms after a 250-1000 ms delay). No repeat
    /// for this long means its key-up never reached us (elevated window, lock screen,
    /// Ctrl+Alt+Del), so the swallowed key is really up. Before this, Win stayed "held"
    /// forever and a plain Ctrl press started dictation.
    const EATEN_STALE_MS: u64 = 1_200;

    fn clock() -> u64 {
        static START: std::sync::OnceLock<std::time::Instant> = std::sync::OnceLock::new();
        START.get_or_init(std::time::Instant::now).elapsed().as_millis() as u64
    }

    fn eaten_key_stale() -> bool {
        clock().saturating_sub(LAST_EATEN_MS.load(Ordering::SeqCst)) > EATEN_STALE_MS
    }

    pub fn install(app: &AppHandle, combo: &str, mode: &str) -> Result<(), String> {
        uninstall();
        let kind = match combo {
            "ctrl+super" => ComboKind::CtrlWin,
            "ctrl+shift+z" => ComboKind::CtrlShiftZ,
            other => return Err(format!("Unsupported LL-hook combo '{other}'")),
        };
        *APP.lock().unwrap() = Some(app.clone());
        *MODE.lock().unwrap() = mode.to_string();
        *KIND.lock().unwrap() = kind;
        COMBO_ACTIVE.store(false, Ordering::SeqCst);
        ATE_WIN_DOWN.store(false, Ordering::SeqCst);
        ATE_Z_DOWN.store(false, Ordering::SeqCst);
        EDGE_GEN.fetch_add(1, Ordering::SeqCst);
        CTRL_DOWN.store(ctrl_physically_down(), Ordering::SeqCst);
        WIN_DOWN.store(win_physically_down(), Ordering::SeqCst);
        SHIFT_DOWN.store(shift_physically_down(), Ordering::SeqCst);
        Z_DOWN.store(z_physically_down(), Ordering::SeqCst);

        let (tx, rx) = std::sync::mpsc::channel::<Result<u32, String>>();
        let join = thread::spawn(move || {
            let hook = match unsafe {
                SetWindowsHookExW(WH_KEYBOARD_LL, Some(low_level_proc), None, 0)
            } {
                Ok(h) => h,
                Err(e) => {
                    let _ = tx.send(Err(format!("SetWindowsHookExW failed: {e}")));
                    return;
                }
            };

            let thread_id = unsafe { windows::Win32::System::Threading::GetCurrentThreadId() };
            if tx.send(Ok(thread_id)).is_err() {
                unsafe {
                    let _ = UnhookWindowsHookEx(hook);
                }
                return;
            }

            let mut msg = MSG::default();
            unsafe {
                while GetMessageW(&mut msg, None, 0, 0).as_bool() {
                    let _ = TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
                let _ = UnhookWindowsHookEx(hook);
            }
        });

        let thread_id = rx
            .recv()
            .map_err(|e| format!("hook thread channel: {e}"))??;

        *HOOK_THREAD.lock().unwrap() = Some(HookThread {
            thread_id,
            join: Some(join),
        });

        // Idle heal: catch sticky modifiers after sleep / focus loss / missed KEYUP.
        HEAL_STOP.store(false, Ordering::SeqCst);
        thread::spawn(|| {
            while !HEAL_STOP.load(Ordering::SeqCst) {
                thread::sleep(Duration::from_millis(80));
                if HEAL_STOP.load(Ordering::SeqCst) {
                    break;
                }
                if needs_heal_poll() {
                    reconcile_modifiers();
                }
            }
        });

        Ok(())
    }

    pub fn uninstall() {
        HEAL_STOP.store(true, Ordering::SeqCst);
        EDGE_GEN.fetch_add(1, Ordering::SeqCst);
        COMBO_ACTIVE.store(false, Ordering::SeqCst);
        // If we ate Win-down, synthesize Win-up so the OS isn't left with Win stuck.
        if ATE_WIN_DOWN.swap(false, Ordering::SeqCst) {
            synthesize_win_up();
        }
        ATE_Z_DOWN.store(false, Ordering::SeqCst);
        CTRL_DOWN.store(false, Ordering::SeqCst);
        WIN_DOWN.store(false, Ordering::SeqCst);
        SHIFT_DOWN.store(false, Ordering::SeqCst);
        Z_DOWN.store(false, Ordering::SeqCst);
        if let Some(mut ht) = HOOK_THREAD.lock().unwrap().take() {
            unsafe {
                let _ = PostThreadMessageW(ht.thread_id, WM_QUIT, WPARAM(0), LPARAM(0));
            }
            if let Some(join) = ht.join.take() {
                let _ = join.join();
            }
        }
        *APP.lock().unwrap() = None;
    }

    fn needs_heal_poll() -> bool {
        CTRL_DOWN.load(Ordering::SeqCst)
            || WIN_DOWN.load(Ordering::SeqCst)
            || SHIFT_DOWN.load(Ordering::SeqCst)
            || Z_DOWN.load(Ordering::SeqCst)
            || COMBO_ACTIVE.load(Ordering::SeqCst)
            || ATE_WIN_DOWN.load(Ordering::SeqCst)
            || ATE_Z_DOWN.load(Ordering::SeqCst)
    }

    fn combo_kind() -> ComboKind {
        *KIND.lock().unwrap()
    }

    fn combo_held() -> bool {
        match combo_kind() {
            ComboKind::CtrlWin => {
                CTRL_DOWN.load(Ordering::SeqCst) && WIN_DOWN.load(Ordering::SeqCst)
            }
            ComboKind::CtrlShiftZ => {
                CTRL_DOWN.load(Ordering::SeqCst)
                    && SHIFT_DOWN.load(Ordering::SeqCst)
                    && Z_DOWN.load(Ordering::SeqCst)
            }
        }
    }

    /// Physical check that respects swallowed keys (OS won't show them as down).
    fn combo_physically_ok() -> bool {
        match combo_kind() {
            ComboKind::CtrlWin => {
                if !ctrl_physically_down() {
                    return false;
                }
                // Eaten Win never reaches GetAsyncKeyState — trust our atomic.
                if ATE_WIN_DOWN.load(Ordering::SeqCst) {
                    WIN_DOWN.load(Ordering::SeqCst)
                } else {
                    win_physically_down()
                }
            }
            ComboKind::CtrlShiftZ => {
                if !ctrl_physically_down() || !shift_physically_down() {
                    return false;
                }
                if ATE_Z_DOWN.load(Ordering::SeqCst) {
                    Z_DOWN.load(Ordering::SeqCst)
                } else {
                    z_physically_down()
                }
            }
        }
    }

    fn ctrl_physically_down() -> bool {
        unsafe { GetAsyncKeyState(VK_CONTROL.0 as i32) < 0 }
    }

    fn win_physically_down() -> bool {
        unsafe {
            GetAsyncKeyState(VK_LWIN.0 as i32) < 0 || GetAsyncKeyState(VK_RWIN.0 as i32) < 0
        }
    }

    fn shift_physically_down() -> bool {
        unsafe { GetAsyncKeyState(VK_SHIFT.0 as i32) < 0 }
    }

    fn z_physically_down() -> bool {
        unsafe { GetAsyncKeyState(VK_Z as i32) < 0 }
    }

    fn is_ctrl_vk(vk: u32) -> bool {
        vk == VK_CONTROL.0 as u32
            || vk == VK_LCONTROL.0 as u32
            || vk == VK_RCONTROL.0 as u32
    }

    fn is_win_vk(vk: u32) -> bool {
        vk == VK_LWIN.0 as u32 || vk == VK_RWIN.0 as u32
    }

    fn is_shift_vk(vk: u32) -> bool {
        vk == VK_SHIFT.0 as u32
            || vk == VK_LSHIFT.0 as u32
            || vk == VK_RSHIFT.0 as u32
    }

    fn is_z_vk(vk: u32) -> bool {
        vk == VK_Z
    }

    /// Cancel the "Win is held → open Start on release" latch without eating Win-up.
    fn disarm_win_start_menu() {
        unsafe {
            let mut inputs = [
                INPUT {
                    r#type: INPUT_KEYBOARD,
                    Anonymous: INPUT_0 {
                        ki: KEYBDINPUT {
                            wVk: VIRTUAL_KEY(VK_DISARM),
                            wScan: 0,
                            dwFlags: Default::default(),
                            time: 0,
                            dwExtraInfo: 0,
                        },
                    },
                },
                INPUT {
                    r#type: INPUT_KEYBOARD,
                    Anonymous: INPUT_0 {
                        ki: KEYBDINPUT {
                            wVk: VIRTUAL_KEY(VK_DISARM),
                            wScan: 0,
                            dwFlags: KEYEVENTF_KEYUP,
                            time: 0,
                            dwExtraInfo: 0,
                        },
                    },
                },
            ];
            let _ = SendInput(&mut inputs, std::mem::size_of::<INPUT>() as i32);
        }
    }

    fn synthesize_win_up() {
        unsafe {
            let mut inputs = [
                INPUT {
                    r#type: INPUT_KEYBOARD,
                    Anonymous: INPUT_0 {
                        ki: KEYBDINPUT {
                            wVk: VK_LWIN,
                            wScan: 0,
                            dwFlags: KEYEVENTF_KEYUP,
                            time: 0,
                            dwExtraInfo: 0,
                        },
                    },
                },
                INPUT {
                    r#type: INPUT_KEYBOARD,
                    Anonymous: INPUT_0 {
                        ki: KEYBDINPUT {
                            wVk: VK_RWIN,
                            wScan: 0,
                            dwFlags: KEYEVENTF_KEYUP,
                            time: 0,
                            dwExtraInfo: 0,
                        },
                    },
                },
            ];
            let _ = SendInput(&mut inputs, std::mem::size_of::<INPUT>() as i32);
        }
    }

    fn fire_pressed() {
        let gen = EDGE_GEN.fetch_add(1, Ordering::SeqCst).wrapping_add(1);
        let Some(app) = APP.lock().unwrap().clone() else {
            return;
        };
        let mode = MODE.lock().unwrap().clone();
        thread::spawn(move || {
            // Tiny debounce for key-order flicker (Ctrl then Win within 1ms).
            thread::sleep(Duration::from_millis(1));
            if EDGE_GEN.load(Ordering::SeqCst) != gen {
                return;
            }
            // Soft sync only — never clear swallowed-key atomics from OS here.
            let _ = sync_modifier_atomics();
            if !combo_held() {
                return;
            }
            // Critical: do NOT clear COMBO_ACTIVE on a soft physical miss.
            // Clearing it made release a no-op ("press and nothing / stuck").
            // The key that completed the combo isn't in GetAsyncKeyState until the hook
            // returns (Win-then-Ctrl): give the OS a moment instead of dropping the press.
            let mut ok = combo_physically_ok();
            for _ in 0..8 {
                if ok || EDGE_GEN.load(Ordering::SeqCst) != gen {
                    break;
                }
                thread::sleep(Duration::from_millis(5));
                ok = combo_physically_ok();
            }
            if !ok || EDGE_GEN.load(Ordering::SeqCst) != gen {
                log::warn!("Hotkey press dropped: combo not physically down");
                return;
            }

            let mode_now = app
                .try_state::<Store>()
                .and_then(|s| s.get_setting("hotkey_mode").ok().flatten())
                .unwrap_or(mode);

            super::on_press(&app, &mode_now);
        });
    }

    fn fire_released() {
        let gen = EDGE_GEN.fetch_add(1, Ordering::SeqCst).wrapping_add(1);
        let Some(app) = APP.lock().unwrap().clone() else {
            return;
        };
        let mode = MODE.lock().unwrap().clone();
        thread::spawn(move || {
            // Debounce: key bounce / finger re-grip under this never counts as a release.
            thread::sleep(Duration::from_millis(40));
            if EDGE_GEN.load(Ordering::SeqCst) != gen {
                return;
            }
            let _ = sync_modifier_atomics();
            if combo_held() {
                return;
            }

            // If we ate Win-down but OS still thinks Win is held after release,
            // synthesize Win-up so Start / sticky Win can't linger.
            if combo_kind() == ComboKind::CtrlWin {
                if ATE_WIN_DOWN.load(Ordering::SeqCst) && !win_physically_down() {
                    ATE_WIN_DOWN.store(false, Ordering::SeqCst);
                } else if ATE_WIN_DOWN.swap(false, Ordering::SeqCst) && win_physically_down() {
                    synthesize_win_up();
                }
            }

            let mode_now = app
                .try_state::<Store>()
                .and_then(|s| s.get_setting("hotkey_mode").ok().flatten())
                .unwrap_or(mode);
            super::on_release(&app, &mode_now);
        });
    }

    fn update_combo_state() {
        let want = combo_held();
        let was = COMBO_ACTIVE.swap(want, Ordering::SeqCst);
        if want && !was {
            fire_pressed();
        } else if !want && was {
            fire_released();
        }
    }

    /// Sync atomics from OS without clobbering swallowed keys.
    /// Safe inside debounce workers and the heal thread.
    fn sync_modifier_atomics() -> bool {
        let ctrl_os = ctrl_physically_down();
        let mut changed = false;

        if CTRL_DOWN.load(Ordering::SeqCst) != ctrl_os {
            CTRL_DOWN.store(ctrl_os, Ordering::SeqCst);
            changed = true;
        }

        match combo_kind() {
            ComboKind::CtrlWin => {
                // While we ate Win-down, GetAsyncKeyState is wrong (key never
                // reached the OS). Trust WIN_DOWN from the hook until Win-up.
                if ATE_WIN_DOWN.load(Ordering::SeqCst) && eaten_key_stale() {
                    log::warn!("Win key-up was missed; clearing swallowed Win");
                    ATE_WIN_DOWN.store(false, Ordering::SeqCst);
                }
                if !ATE_WIN_DOWN.load(Ordering::SeqCst) {
                    let win_os = win_physically_down();
                    if WIN_DOWN.load(Ordering::SeqCst) != win_os {
                        WIN_DOWN.store(win_os, Ordering::SeqCst);
                        changed = true;
                    }
                }
            }
            ComboKind::CtrlShiftZ => {
                let shift_os = shift_physically_down();
                if SHIFT_DOWN.load(Ordering::SeqCst) != shift_os {
                    SHIFT_DOWN.store(shift_os, Ordering::SeqCst);
                    changed = true;
                }
                // Same swallow rule as Win: don't clear Z from OS while eaten.
                if ATE_Z_DOWN.load(Ordering::SeqCst) && eaten_key_stale() && !z_physically_down() {
                    log::warn!("Z key-up was missed; clearing swallowed Z");
                    ATE_Z_DOWN.store(false, Ordering::SeqCst);
                }
                if !ATE_Z_DOWN.load(Ordering::SeqCst) {
                    let z_os = z_physically_down();
                    if Z_DOWN.load(Ordering::SeqCst) != z_os {
                        Z_DOWN.store(z_os, Ordering::SeqCst);
                        changed = true;
                    }
                }
            }
        }
        changed
    }

    fn reconcile_modifiers() {
        if sync_modifier_atomics() {
            update_combo_state();
        }
    }

    unsafe extern "system" fn low_level_proc(
        code: i32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        if code < 0 {
            return unsafe { CallNextHookEx(None, code, wparam, lparam) };
        }

        let info = unsafe { &*(lparam.0 as *const KBDLLHOOKSTRUCT) };
        let vk = info.vkCode;
        let msg = wparam.0 as u32;
        let is_down = msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN;
        let is_up = msg == WM_KEYUP || msg == WM_SYSKEYUP;

        // Ignore injected input (clipboard Ctrl+V, our disarm key, synthetic Win-up).
        if info.flags.contains(LLKHF_INJECTED) {
            return unsafe { CallNextHookEx(None, code, wparam, lparam) };
        }

        let kind = combo_kind();
        let mut eat = false;

        if is_ctrl_vk(vk) {
            if is_down {
                CTRL_DOWN.store(true, Ordering::SeqCst);
                if kind == ComboKind::CtrlWin
                    && WIN_DOWN.load(Ordering::SeqCst)
                    && !ATE_WIN_DOWN.load(Ordering::SeqCst)
                {
                    // Win-then-Ctrl: disarm Start without eating Win-up.
                    disarm_win_start_menu();
                }
            } else if is_up {
                CTRL_DOWN.store(false, Ordering::SeqCst);
            }
            update_combo_state();
        } else if kind == ComboKind::CtrlWin && is_win_vk(vk) {
            if is_down {
                WIN_DOWN.store(true, Ordering::SeqCst);
                // Swallow Win only when Ctrl is already held (Ctrl-then-Win).
                if CTRL_DOWN.load(Ordering::SeqCst) || ATE_WIN_DOWN.load(Ordering::SeqCst) {
                    ATE_WIN_DOWN.store(true, Ordering::SeqCst);
                    LAST_EATEN_MS.store(clock(), Ordering::SeqCst);
                    eat = true;
                }
                update_combo_state();
            } else if is_up {
                WIN_DOWN.store(false, Ordering::SeqCst);
                if ATE_WIN_DOWN.swap(false, Ordering::SeqCst) {
                    eat = true;
                }
                update_combo_state();
            }
        } else if kind == ComboKind::CtrlShiftZ && is_shift_vk(vk) {
            if is_down {
                SHIFT_DOWN.store(true, Ordering::SeqCst);
            } else if is_up {
                SHIFT_DOWN.store(false, Ordering::SeqCst);
            }
            update_combo_state();
        } else if kind == ComboKind::CtrlShiftZ && is_z_vk(vk) {
            if is_down {
                Z_DOWN.store(true, Ordering::SeqCst);
                // Eat Z whenever Ctrl+Shift are held, or we already swallowed this
                // press (auto-repeat / release-order). Prevents Ctrl+Z undo when
                // Shift lifts first while Z is still held.
                if (CTRL_DOWN.load(Ordering::SeqCst) && SHIFT_DOWN.load(Ordering::SeqCst))
                    || ATE_Z_DOWN.load(Ordering::SeqCst)
                {
                    ATE_Z_DOWN.store(true, Ordering::SeqCst);
                    LAST_EATEN_MS.store(clock(), Ordering::SeqCst);
                    eat = true;
                }
                update_combo_state();
            } else if is_up {
                Z_DOWN.store(false, Ordering::SeqCst);
                if ATE_Z_DOWN.swap(false, Ordering::SeqCst) {
                    eat = true;
                }
                update_combo_state();
            }
        } else if is_down {
            // Foreign key while modifiers look stuck — soft heal (non-swallowed only).
            reconcile_modifiers();
        }

        if eat {
            LRESULT(1)
        } else {
            unsafe { CallNextHookEx(None, code, wparam, lparam) }
        }
    }
}

#[cfg(test)]
mod tap_tests {
    use super::*;

    #[test]
    fn hold_starts_and_release_stops() {
        let mut t = TapState::default();
        let t0 = Instant::now();
        assert_eq!(t.down(t0, false), TapAction::Start);
        assert_eq!(t.down(t0 + Duration::from_millis(100), true), TapAction::Nothing);
        assert_eq!(t.up(t0 + Duration::from_millis(900)), TapAction::Stop);
    }

    #[test]
    fn quick_tap_waits_then_stops() {
        let mut t = TapState::default();
        let t0 = Instant::now();
        t.down(t0, false);
        let TapAction::StopAfterWait(g) = t.up(t0 + Duration::from_millis(150)) else { panic!() };
        assert!(t.wait_over(g));
    }

    #[test]
    fn double_tap_locks_hands_free_and_next_tap_stops() {
        let mut t = TapState::default();
        let t0 = Instant::now();
        t.down(t0, false);
        let TapAction::StopAfterWait(g) = t.up(t0 + Duration::from_millis(120)) else { panic!() };
        assert_eq!(t.down(t0 + Duration::from_millis(280), true), TapAction::Lock);
        assert!(!t.wait_over(g), "the pending stop must be cancelled");
        assert_eq!(t.up(t0 + Duration::from_millis(400)), TapAction::Nothing);
        assert_eq!(t.down(t0 + Duration::from_secs(9), true), TapAction::Stop);
        assert_eq!(t.up(t0 + Duration::from_millis(9100)), TapAction::Nothing);
    }

    #[test]
    fn regrip_during_hold_never_locks_hands_free() {
        // Press, a 30 ms flicker 100 ms in, keep holding, release: plain push-to-talk.
        let mut t = TapState::default();
        let t0 = Instant::now();
        assert_eq!(t.down(t0, false), TapAction::Start);
        let TapAction::StopAfterWait(g) = t.up(t0 + Duration::from_millis(100)) else { panic!() };
        assert_eq!(t.down(t0 + Duration::from_millis(130), true), TapAction::Nothing);
        assert!(!t.wait_over(g), "the flicker must not stop the take");
        assert_eq!(t.up(t0 + Duration::from_secs(4)), TapAction::Stop);
    }

    #[test]
    fn short_hold_over_tap_limit_stops_at_once() {
        let mut t = TapState::default();
        let t0 = Instant::now();
        t.down(t0, false);
        assert_eq!(t.up(t0 + Duration::from_millis(300)), TapAction::Stop);
    }

    #[test]
    fn lock_resets_when_session_ended_elsewhere() {
        let mut t = TapState::default();
        let t0 = Instant::now();
        t.down(t0, false);
        t.up(t0 + Duration::from_millis(100));
        t.down(t0 + Duration::from_millis(200), true);
        // Esc or the length cap ended the session; the next press starts fresh.
        assert_eq!(t.down(t0 + Duration::from_secs(5), false), TapAction::Start);
    }
}

/// Optional mouse trigger (Settings → "Mouse button"): middle click or side buttons 4/5
/// act exactly like the dictation hotkey (hold, double-tap hands-free). No vendor software.
#[cfg(windows)]
pub mod mouse_hook {
    use std::sync::atomic::{AtomicU32, Ordering};
    use std::sync::Mutex;
    use std::thread;

    use tauri::{AppHandle, Manager};
    use windows::Win32::Foundation::{LPARAM, LRESULT, WPARAM};
    use windows::Win32::UI::WindowsAndMessaging::{
        CallNextHookEx, DispatchMessageW, GetMessageW, PostThreadMessageW, SetWindowsHookExW,
        TranslateMessage, UnhookWindowsHookEx, LLMHF_INJECTED, MSG, MSLLHOOKSTRUCT, WH_MOUSE_LL,
        WM_MBUTTONDOWN, WM_MBUTTONUP, WM_QUIT, WM_XBUTTONDOWN, WM_XBUTTONUP,
    };

    use crate::store::Store;

    /// 0 = off, 1 = middle, 2 = side button 4 (back), 3 = side button 5 (forward).
    static BUTTON: AtomicU32 = AtomicU32::new(0);
    static THREAD_ID: AtomicU32 = AtomicU32::new(0);
    static APP: Mutex<Option<AppHandle>> = Mutex::new(None);

    fn code(setting: &str) -> u32 {
        match setting {
            "middle" => 1,
            "x1" => 2,
            "x2" => 3,
            _ => 0,
        }
    }

    /// Install, change or remove the hook to match the `mouse_hotkey` setting.
    pub fn apply(app: &AppHandle) {
        let setting = app
            .state::<Store>()
            .get_setting("mouse_hotkey")
            .ok()
            .flatten()
            .unwrap_or_default();
        let want = code(&setting);
        BUTTON.store(want, Ordering::SeqCst);
        *APP.lock().unwrap() = Some(app.clone());
        let running = THREAD_ID.load(Ordering::SeqCst);
        if want == 0 && running != 0 {
            unsafe {
                let _ = PostThreadMessageW(running, WM_QUIT, WPARAM(0), LPARAM(0));
            }
            THREAD_ID.store(0, Ordering::SeqCst);
        } else if want != 0 && running == 0 {
            thread::spawn(|| unsafe {
                let Ok(hook) = SetWindowsHookExW(WH_MOUSE_LL, Some(proc), None, 0) else {
                    log::error!("Mouse hotkey hook failed to install");
                    return;
                };
                THREAD_ID.store(
                    windows::Win32::System::Threading::GetCurrentThreadId(),
                    Ordering::SeqCst,
                );
                let mut msg = MSG::default();
                while GetMessageW(&mut msg, None, 0, 0).as_bool() {
                    let _ = TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
                let _ = UnhookWindowsHookEx(hook);
            });
        }
    }

    /// Which configured button (if any) this event is, and whether it went down.
    fn matches(button: u32, msg: u32, mouse_data: u32) -> Option<bool> {
        let xbutton = (mouse_data >> 16) & 0xFFFF;
        match (button, msg) {
            (1, WM_MBUTTONDOWN) => Some(true),
            (1, WM_MBUTTONUP) => Some(false),
            (2, WM_XBUTTONDOWN) if xbutton == 1 => Some(true),
            (2, WM_XBUTTONUP) if xbutton == 1 => Some(false),
            (3, WM_XBUTTONDOWN) if xbutton == 2 => Some(true),
            (3, WM_XBUTTONUP) if xbutton == 2 => Some(false),
            _ => None,
        }
    }

    unsafe extern "system" fn proc(code: i32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
        if code >= 0 {
            let info = &*(lparam.0 as *const MSLLHOOKSTRUCT);
            let injected = info.flags & LLMHF_INJECTED != 0;
            let button = BUTTON.load(Ordering::SeqCst);
            if !injected {
                if let Some(down) = matches(button, wparam.0 as u32, info.mouseData) {
                    // Never block the hook thread: Windows drops slow LL hooks.
                    if let Some(app) = APP.lock().unwrap().clone() {
                        thread::spawn(move || {
                            let mode = super::get_hotkey_mode(&app);
                            if down {
                                super::on_press(&app, &mode);
                            } else {
                                super::on_release(&app, &mode);
                            }
                        });
                    }
                    // Swallow it so Back/Forward or middle-click paste don't also fire.
                    return LRESULT(1);
                }
            }
        }
        CallNextHookEx(None, code, wparam, lparam)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn only_the_chosen_button_matches() {
            assert_eq!(matches(1, WM_MBUTTONDOWN, 0), Some(true));
            assert_eq!(matches(2, WM_XBUTTONDOWN, 1 << 16), Some(true));
            assert_eq!(matches(2, WM_XBUTTONUP, 1 << 16), Some(false));
            assert_eq!(matches(2, WM_XBUTTONDOWN, 2 << 16), None);
            assert_eq!(matches(3, WM_XBUTTONDOWN, 2 << 16), Some(true));
            assert_eq!(matches(0, WM_MBUTTONDOWN, 0), None);
        }
    }
}
