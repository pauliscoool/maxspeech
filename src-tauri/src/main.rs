#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio;
mod autocorrect;
mod context;
mod corrections;
mod enhancer;
#[cfg(windows)]
mod field;
mod go_first;
mod hotkey;
mod i18n;
mod inject;
mod leveler;
mod local_models;
mod local_stt;
#[cfg(target_os = "macos")]
mod mac;
mod overlay_win;
mod pipeline;
mod plan;
mod profiles;
mod recording;
mod secrets;
mod sound;
mod store;
mod stt;
mod win_update;

use store::Store;
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    Emitter, Manager, WebviewUrl, WebviewWindowBuilder,
};

/// Native error dialog — works even when the WebView never starts.
pub(crate) fn show_native_error(title: &str, message: &str) {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        use windows::core::PCWSTR;
        use windows::Win32::UI::WindowsAndMessaging::{MessageBoxW, MB_ICONERROR, MB_OK};
        let to_wide = |s: &str| {
            std::ffi::OsStr::new(s)
                .encode_wide()
                .chain(std::iter::once(0))
                .collect::<Vec<u16>>()
        };
        let t = to_wide(title);
        let m = to_wide(message);
        unsafe {
            let _ = MessageBoxW(
                None,
                PCWSTR(m.as_ptr()),
                PCWSTR(t.as_ptr()),
                MB_OK | MB_ICONERROR,
            );
        }
    }
    #[cfg(target_os = "macos")]
    {
        // The texts go in as arguments, so nothing in them can run as script.
        let script = "on run argv\ndisplay alert (item 1 of argv) message (item 2 of argv) as critical\nend run";
        let _ = std::process::Command::new("/usr/bin/osascript").args(["-e", script, title, message]).status();
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    eprintln!("{title}: {message}");
}

fn logs_dir() -> std::path::PathBuf {
    std::path::PathBuf::from(store::data_dir()).join("logs")
}

fn ensure_logs_dir() {
    let dir = logs_dir();
    let _ = std::fs::create_dir_all(&dir);
    // Plain guide so anyone opening the folder knows which file to read first.
    let guide = dir.join("README.txt");
    if !guide.exists() {
        let _ = std::fs::write(
            guide,
            "MaxSpeech logs — start here\r\n\
             \r\n\
             session.log   = plain English timeline (start, quit, crash, close)\r\n\
             maxspeech.log = detailed technical log\r\n\
             crash.log     = panics / fatal errors only\r\n\
             diagnose.txt  = snapshot from --diagnose\r\n\
             \r\n\
             If the app freezes or closes oddly, send session.log + the last\r\n\
             lines of maxspeech.log.\r\n",
        );
    }
}

fn append_log_file(name: &str, text: &str) {
    ensure_logs_dir();
    let path = logs_dir().join(name);
    let _ = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&path)
        .and_then(|mut f| {
            use std::io::Write;
            f.write_all(text.as_bytes())
        });
}

/// Plain-English lifecycle line. Easy to skim after a crash or close.
fn append_session_log(event: &str) {
    let stamp = chrono::Local::now().format("%Y-%m-%d %H:%M:%S");
    append_log_file("session.log", &format!("[{stamp}] {event}\n"));
    log::info!("SESSION: {event}");
}

/// When the user asked for the window, and how, until its page is on screen.
static WINDOW_ASKED: std::sync::Mutex<Option<(std::time::Instant, &str)>> = std::sync::Mutex::new(None);
/// A page that never reports must not hold up the speech model.
const WINDOW_WAIT: std::time::Duration = std::time::Duration::from_secs(10);

/// The pill and the speech model wait while the window opens.
fn window_opening() -> bool {
    WINDOW_ASKED.lock().unwrap().is_some_and(|(asked, _)| asked.elapsed() < WINDOW_WAIT)
}

/// Starts the clock, unless one is running: a slow start stays "app start".
fn window_asked(how: &'static str) {
    WINDOW_ASKED.lock().unwrap().get_or_insert((std::time::Instant::now(), how));
}

/// The web engine gives a hidden page the lowest priority. Ours loads while hidden, and on a busy
/// PC that took 4 to 40 seconds instead of 1.5.
#[cfg(windows)]
fn keep_hidden_pages_running() {
    const VAR: &str = "WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS";
    const FLAG: &str = "--disable-renderer-backgrounding";
    let set = std::env::var(VAR).unwrap_or_default();
    if !set.contains(FLAG) {
        std::env::set_var(VAR, format!("{set} {FLAG}"));
    }
}

#[tauri::command]
fn window_ready() {
    if let Some((asked, how)) = WINDOW_ASKED.lock().unwrap().take() {
        log::info!("Menu timing: {how}, ready after {} ms", asked.elapsed().as_millis());
    }
}

fn append_crash_log(text: &str) {
    let stamp = chrono::Local::now().format("%Y-%m-%d %H:%M:%S");
    let line = format!("\n===== {stamp} =====\n{text}\n");
    append_log_file("crash.log", &line);
    append_session_log(&format!("CRASH: {}", text.lines().next().unwrap_or("unknown")));
}

fn install_panic_hook() {
    std::panic::set_hook(Box::new(|info| {
        let loc = info
            .location()
            .map(|l| format!("{}:{}:{}", l.file(), l.line(), l.column()))
            .unwrap_or_else(|| "unknown".into());
        let payload = if let Some(s) = info.payload().downcast_ref::<&str>() {
            (*s).to_string()
        } else if let Some(s) = info.payload().downcast_ref::<String>() {
            s.clone()
        } else {
            "unknown panic".into()
        };
        let msg = format!("MaxSpeech crashed at {loc}\n\n{payload}\n\nA crash log was written to:\n{}", logs_dir().join("crash.log").display());
        append_crash_log(&msg);
        show_native_error("MaxSpeech crashed", &msg);
    }));
}

/// Returns WebView2 Evergreen Runtime version, if installed.
fn webview2_runtime_version() -> Option<String> {
    #[cfg(windows)]
    {
        use windows::core::PCWSTR;
        use windows::Win32::System::Registry::{
            RegCloseKey, RegGetValueW, RegOpenKeyExW, HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE,
            KEY_READ, RRF_RT_REG_SZ,
        };

        const GUID: &str = r"SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}";
        const GUID_NATIVE: &str =
            r"SOFTWARE\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}";

        fn read_pv(root: windows::Win32::System::Registry::HKEY, subkey: &str) -> Option<String> {
            unsafe {
                let sub = subkey
                    .encode_utf16()
                    .chain(std::iter::once(0))
                    .collect::<Vec<u16>>();
                let mut hkey = Default::default();
                if RegOpenKeyExW(root, PCWSTR(sub.as_ptr()), Some(0), KEY_READ, &mut hkey).is_err() {
                    return None;
                }
                let name: Vec<u16> = "pv\0".encode_utf16().collect();
                let mut buf = vec![0u16; 64];
                let mut size = (buf.len() * 2) as u32;
                let status = RegGetValueW(
                    hkey,
                    None,
                    PCWSTR(name.as_ptr()),
                    RRF_RT_REG_SZ,
                    None,
                    Some(buf.as_mut_ptr() as *mut _),
                    Some(&mut size),
                );
                let _ = RegCloseKey(hkey);
                if status.is_err() {
                    return None;
                }
                let nul = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
                let s = String::from_utf16_lossy(&buf[..nul]).trim().to_string();
                if s.is_empty() || s == "0.0.0.0" {
                    None
                } else {
                    Some(s)
                }
            }
        }

        read_pv(HKEY_LOCAL_MACHINE, GUID)
            .or_else(|| read_pv(HKEY_LOCAL_MACHINE, GUID_NATIVE))
            .or_else(|| read_pv(HKEY_CURRENT_USER, GUID))
            .or_else(|| read_pv(HKEY_CURRENT_USER, GUID_NATIVE))
    }
    #[cfg(not(windows))]
    {
        None
    }
}

fn preflight_webview2() -> Result<(), String> {
    #[cfg(windows)]
    {
        if webview2_runtime_version().is_some() {
            return Ok(());
        }
        Err(
            "Microsoft Edge WebView2 Runtime is not installed.\n\n\
             MaxSpeech needs WebView2 to show its windows.\n\n\
             1. Install it from:\n\
                https://go.microsoft.com/fwlink/p/?LinkId=2124703\n\
             2. Then run MaxSpeech again.\n\n\
             (The full MaxSpeech installer also embeds WebView2.)"
                .into(),
        )
    }
    #[cfg(not(windows))]
    {
        Ok(())
    }
}

fn write_diagnose_report() -> Result<std::path::PathBuf, String> {
    ensure_logs_dir();
    let path = logs_dir().join("diagnose.txt");
    let data = store::data_dir();
    let db = std::path::Path::new(&data).join("maxspeech.db");
    let exe = std::env::current_exe()
        .map(|p| p.display().to_string())
        .unwrap_or_else(|_| "(unknown)".into());
    let wv = webview2_runtime_version().unwrap_or_else(|| "(not found)".into());
    let onboarded = Store::new()
        .ok()
        .map(|s| s.is_onboarded())
        .map(|b| b.to_string())
        .unwrap_or_else(|| "(db unavailable)".into());
    let body = format!(
        "MaxSpeech diagnose\n\
         time: {}\n\
         exe: {exe}\n\
         data_dir: {data}\n\
         db_exists: {}\n\
         db_path: {}\n\
         webview2: {wv}\n\
         onboarded: {onboarded}\n\
         args: {:?}\n\
         os: {}\n\
         arch: {}\n",
        chrono::Local::now().to_rfc3339(),
        db.exists(),
        db.display(),
        std::env::args().collect::<Vec<_>>(),
        std::env::consts::OS,
        std::env::consts::ARCH,
    );
    std::fs::write(&path, body).map_err(|e| e.to_string())?;
    Ok(path)
}

/// Deepgram `language` and its `language_hint`s from settings.
fn stt_language_from_store(store: &Store) -> (String, Vec<String>) {
    let tier = store
        .get_plan_status()
        .map(|s| s.tier)
        .unwrap_or(plan::PlanTier::Free);
    let multi_allowed = tier != plan::PlanTier::Free;
    let multilingual = multi_allowed
        && store
            .get_setting("stt_multilingual")
            .ok()
            .flatten()
            .as_deref()
            == Some("true");
    let languages = stt::deepgram::parse_languages_setting(
        store
            .get_setting("stt_languages")
            .ok()
            .flatten()
            .as_deref(),
    );
    let languages = stt::deepgram::effective_languages(multilingual, &languages);
    let language = stt::deepgram::resolve_language(multilingual, &languages);
    let hints = stt::deepgram::language_hints(&language, &languages);
    (language, hints)
}

#[tauri::command]
async fn save_secret(key: String, value: String) -> Result<(), String> {
    secrets::set_secret(&key, &value).map_err(|e| e.to_string())
}

#[tauri::command]
async fn has_secret(key: String) -> Result<bool, String> {
    Ok(secrets::get_secret(&key)
        .map_err(|e| e.to_string())?
        .map(|v| !v.is_empty())
        .unwrap_or(false))
}

#[tauri::command]
async fn clear_secret(key: String) -> Result<(), String> {
    secrets::delete_secret(&key).map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_setting(app: tauri::AppHandle, key: String) -> Result<String, String> {
    Ok(app
        .state::<Store>()
        .get_setting(&key)
        .map_err(|e| e.to_string())?
        .unwrap_or_default())
}

#[tauri::command]
async fn set_setting(app: tauri::AppHandle, key: String, value: String) -> Result<(), String> {
    let store = app.state::<Store>();
    let tier = store
        .get_plan_status()
        .map(|s| s.tier)
        .unwrap_or(plan::PlanTier::Free);
    let free_tier = tier == plan::PlanTier::Free;

    // Free plan: one language only — block multilingual and multi-select.
    if free_tier && key == "stt_multilingual" && value == "true" {
        return Err("Multilingual requires Starter or higher.".into());
    }
    if key == "use_local_model" && value == "true" && !store.fast_speech_allowed() {
        return Err(i18n::t("fast_locked_pc"));
    }
    if key == "use_local_model" && value == "true" && !local_models::status().installed {
        return Err(i18n::t("fast_missing"));
    }
    let value = if key == "stt_languages" {
        let langs = stt::deepgram::parse_languages_setting(Some(&value));
        let multi = !free_tier
            && store
                .get_setting("stt_multilingual")
                .ok()
                .flatten()
                .as_deref()
                == Some("true");
        let effective = stt::deepgram::effective_languages(multi && !free_tier, &langs);
        serde_json::to_string(&effective).unwrap_or_else(|_| "[\"en\"]".into())
    } else {
        value
    };

    store.set_setting(&key, &value).map_err(|e| e.to_string())?;
    #[cfg(windows)]
    if key == "mouse_hotkey" {
        hotkey::mouse_hook::apply(&app);
    }
    if key == "restore_clipboard" {
        inject::set_restore_clipboard(value == "true");
    }
    if key == "use_local_model" {
        local_stt::set_pinned(value == "true");
    }
    if key == "ui_language" {
        i18n::apply(&app);
        if let Some(tray) = app.tray_by_id("maxspeech-tray") {
            match tray_menu(&app) {
                Ok(menu) => drop(tray.set_menu(Some(menu))),
                Err(e) => log::warn!("Could not translate the tray menu: {e}"),
            }
            let _ = tray.set_tooltip(Some(i18n::t("tray_tip")));
        }
    }
    if key == "autocorrect_enabled" {
        let on = value == "true";
        let handle = app.clone();
        tauri::async_runtime::spawn_blocking(move || autocorrect::set_enabled(&handle, on));
    }
    Ok(())
}

#[tauri::command]
async fn get_autocorrect_status() -> Result<autocorrect::Status, String> {
    Ok(autocorrect::status())
}

#[tauri::command]
fn autocorrect_accept(id: u64) {
    autocorrect::accept(id);
}

#[tauri::command]
fn autocorrect_dismiss(id: u64, ignore: bool) {
    autocorrect::dismiss(id, ignore);
}

#[tauri::command]
async fn get_autocorrect_excluded(app: tauri::AppHandle) -> Result<Vec<String>, String> {
    let mut apps: Vec<String> = autocorrect::excluded_apps(&app.state::<Store>()).into_iter().collect();
    apps.sort();
    Ok(apps)
}

#[tauri::command]
async fn get_autocorrect_ignore(app: tauri::AppHandle) -> Result<Vec<String>, String> {
    app.state::<Store>().get_autocorrect_ignore().map_err(|e| e.to_string())
}

#[tauri::command]
async fn add_autocorrect_ignore(app: tauri::AppHandle, word: String) -> Result<(), String> {
    let word = word.trim();
    if word.is_empty() {
        return Err("Enter a word.".into());
    }
    app.state::<Store>().add_autocorrect_ignore(word).map_err(|e| e.to_string())
}

#[tauri::command]
async fn delete_autocorrect_ignore(app: tauri::AppHandle, word: String) -> Result<(), String> {
    app.state::<Store>().delete_autocorrect_ignore(&word).map_err(|e| e.to_string())
}

#[tauri::command]
async fn list_microphones() -> Result<Vec<audio::MicDeviceInfo>, String> {
    // cpal device enumeration must not run on the async runtime thread on Windows.
    tauri::async_runtime::spawn_blocking(|| {
        audio::list_microphones().map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn get_microphone(app: tauri::AppHandle) -> Result<String, String> {
    let store = app.state::<Store>();
    Ok(store
        .get_setting("mic_device")
        .map_err(|e| e.to_string())?
        .unwrap_or_else(|| audio::MIC_DEVICE_DEFAULT.to_string()))
}

#[tauri::command]
async fn set_microphone(app: tauri::AppHandle, device: String) -> Result<String, String> {
    let store = app.state::<Store>();
    let trimmed = device.trim().to_string();
    let value = if trimmed.is_empty()
        || trimmed.eq_ignore_ascii_case(audio::MIC_DEVICE_DEFAULT)
    {
        audio::MIC_DEVICE_DEFAULT.to_string()
    } else {
        let want = trimmed.clone();
        let mics = tauri::async_runtime::spawn_blocking(move || {
            audio::list_microphones().map_err(|e| e.to_string())
        })
        .await
        .map_err(|e| e.to_string())??;
        audio::resolve_saved_mic_name(&want, &mics)
            .filter(|v| v != audio::MIC_DEVICE_DEFAULT)
            .ok_or_else(|| i18n::t1("mic_not_found", &want))?
    };
    store
        .set_setting("mic_device", &value)
        .map_err(|e| e.to_string())?;
    log::info!("Microphone set to {value}");
    Ok(value)
}

#[tauri::command]
async fn test_microphone(app: tauri::AppHandle) -> Result<audio::MicTestResult, String> {
    let pref = app
        .state::<Store>()
        .get_setting("mic_device")
        .map_err(|e| e.to_string())?
        .filter(|s| !s.trim().is_empty());
    let app2 = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        audio::test_microphone(pref.as_deref(), Some(&app2)).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Can dictations be pasted into other apps? Only macOS asks the user first.
#[tauri::command]
fn typing_allowed(ask: bool) -> bool {
    #[cfg(target_os = "macos")]
    return mac::typing_allowed(ask);
    #[cfg(not(target_os = "macos"))]
    {
        let _ = ask;
        true
    }
}

#[tauri::command]
async fn complete_onboarding(app: tauri::AppHandle) -> Result<(), String> {
    let store = app.state::<Store>();
    store.set_onboarded(true).map_err(|e| e.to_string())?;
    // Fresh install: enable launch-at-startup unless the user already opted out.
    ensure_default_autostart(&app);
    if let Some(w) = app.get_webview_window("onboarding") {
        let _ = w.close();
    }
    open_window(&app, "settings", "MaxSpeech", 935, 612);
    Ok(())
}

#[tauri::command]
async fn get_history(
    app: tauri::AppHandle,
    search: String,
    limit: Option<i64>,
    offset: Option<i64>,
) -> Result<Vec<store::HistoryEntry>, String> {
    let limit = limit.unwrap_or(10);
    let offset = offset.unwrap_or(0);
    tauri::async_runtime::spawn_blocking(move || {
        app.state::<Store>()
            .get_history(&search, limit, offset)
            .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn history_for_upload(
    app: tauri::AppHandle,
    limit: i64,
) -> Result<Vec<store::CloudHistoryRow>, String> {
    tauri::async_runtime::spawn_blocking(move || {
        app.state::<Store>().history_for_upload(limit).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn import_cloud_history(
    app: tauri::AppHandle,
    rows: Vec<store::CloudHistoryRow>,
) -> Result<usize, String> {
    let handle = app.clone();
    let added = tauri::async_runtime::spawn_blocking(move || {
        handle.state::<Store>().import_cloud_history(&rows).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())??;
    if added > 0 {
        let _ = app.emit("history-updated", 0);
    }
    Ok(added)
}

#[tauri::command]
async fn delete_history(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    app.state::<Store>()
        .delete_history(id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn delete_history_many(app: tauri::AppHandle, ids: Vec<i64>) -> Result<usize, String> {
    app.state::<Store>()
        .delete_history_many(&ids)
        .map_err(|e| e.to_string())
}

/// Clear keyring secrets, session meta, and history; reopen onboarding.
#[tauri::command]
async fn clear_session(app: tauri::AppHandle) -> Result<(), String> {
    for key in ["deepgram_api_key", "llm_api_key", "api_key", "openai_api_key"] {
        let _ = secrets::delete_secret(key);
    }

    let store = app.state::<Store>();
    store.clear_all_history().map_err(|e| e.to_string())?;
    store.clear_session_meta().map_err(|e| e.to_string())?;

    // Close main shell window(s) and show onboarding fresh.
    for label in ["settings", "main"] {
        if let Some(w) = app.get_webview_window(label) {
            let _ = w.close();
        }
    }
    if let Some(w) = app.get_webview_window("onboarding") {
        let _ = w.close();
    }
    open_window(&app, "onboarding", &i18n::t("win_welcome"), 560, 520);
    Ok(())
}

#[tauri::command]
async fn get_stats(app: tauri::AppHandle) -> Result<store::Stats, String> {
    tauri::async_runtime::spawn_blocking(move || {
        app.state::<Store>().get_stats().map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn get_dictionary(app: tauri::AppHandle) -> Result<Vec<store::DictWord>, String> {
    app.state::<Store>()
        .get_dictionary()
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn add_dict_word(app: tauri::AppHandle, word: String) -> Result<(), String> {
    app.state::<Store>()
        .add_dict_word(&word, 1.0)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn delete_dict_word(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    app.state::<Store>()
        .delete_dict_word(id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_macros(app: tauri::AppHandle) -> Result<Vec<store::Macro>, String> {
    app.state::<Store>().get_macros().map_err(|e| e.to_string())
}

#[tauri::command]
async fn add_macro(app: tauri::AppHandle, trigger: String, expansion: String) -> Result<(), String> {
    app.state::<Store>()
        .add_macro(&trigger, &expansion)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn delete_macro(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    app.state::<Store>()
        .delete_macro(id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_app_profiles(app: tauri::AppHandle) -> Result<Vec<store::AppProfile>, String> {
    app.state::<Store>()
        .get_app_profiles()
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn update_app_profile(
    app: tauri::AppHandle,
    id: i64,
    tone: Option<String>,
    enabled: Option<bool>,
) -> Result<(), String> {
    app.state::<Store>()
        .update_app_profile(id, tone.as_deref(), enabled)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_user_name() -> Result<String, String> {
    Ok(std::env::var("USERNAME")
        .or_else(|_| std::env::var("USER"))
        .unwrap_or_else(|_| "there".into()))
}

#[tauri::command]
fn local_model_status() -> local_models::Status {
    local_models::status()
}

#[tauri::command]
async fn local_model_download(app: tauri::AppHandle) -> Result<(), String> {
    local_models::download(&app).await
}

#[tauri::command]
fn local_model_cancel() {
    local_models::cancel();
}

#[tauri::command]
fn local_model_delete(app: tauri::AppHandle) -> Result<(), String> {
    local_stt::set_pinned(false);
    local_models::delete()?;
    app.state::<Store>()
        .set_setting("use_local_model", "false")
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn transcribe_file(
    app: tauri::AppHandle,
    path: String,
) -> Result<stt::batch::TranscriptionResult, String> {
    let store = app.state::<Store>();
    let (language, hints) = stt_language_from_store(&store);
    let saved = store.get_dictionary().unwrap_or_default().into_iter().map(|w| w.word).collect();
    let keyterms = stt::deepgram::merge_keyterms(saved);
    stt::batch::transcribe_with_language_and_keyterms(&path, &language, &hints, &keyterms)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn export_transcription(format: String, text: String) -> Result<(), String> {
    stt::batch::export(&format, &text).map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_hotkey(app: tauri::AppHandle) -> Result<String, String> {
    Ok(hotkey::get_hotkey(&app))
}

#[tauri::command]
async fn get_hotkey_mode(app: tauri::AppHandle) -> Result<String, String> {
    Ok(hotkey::get_hotkey_mode(&app))
}

#[tauri::command]
async fn set_hotkey(app: tauri::AppHandle, shortcut: String) -> Result<(), String> {
    hotkey::set_hotkey(&app, &shortcut)
}

#[tauri::command]
async fn set_hotkey_mode(app: tauri::AppHandle, mode: String) -> Result<(), String> {
    hotkey::set_hotkey_mode(&app, &mode)
}

#[tauri::command]
async fn get_plan_status(app: tauri::AppHandle) -> Result<plan::PlanStatus, String> {
    app.state::<Store>()
        .get_plan_status()
        .map_err(|e| e.to_string())
}

fn stored_account_email(store: &Store) -> String {
    store
        .get_setting("account_email")
        .ok()
        .flatten()
        .unwrap_or_default()
        .trim()
        .to_ascii_lowercase()
}

fn is_owner_email(email: &str) -> bool {
    crate::plan::is_owner_email(email)
}

fn require_owner(store: &Store) -> Result<(), String> {
    if is_owner_email(&stored_account_email(store)) {
        Ok(())
    } else {
        Err("Only the owner account can edit usage and other people's plans.".into())
    }
}

#[tauri::command]
async fn set_plan_tier(app: tauri::AppHandle, tier: String) -> Result<plan::PlanStatus, String> {
    let store = app.state::<Store>();
    let parsed = plan::PlanTier::parse(&tier);
    let email = stored_account_email(&store);

    match parsed {
        plan::PlanTier::Free => {}
        plan::PlanTier::Starter | plan::PlanTier::Pro | plan::PlanTier::Max => {
            if !is_owner_email(&email) {
                return Err(
                    "Payment checkout coming soon for paid plans. Free plan stays available."
                        .into(),
                );
            }
        }
    }

    store.set_plan_tier(parsed).map_err(|e| e.to_string())?;
    store.get_plan_status().map_err(|e| e.to_string())
}

/// Apply a plan from cloud sync without the checkout gate (already entitled).
#[tauri::command]
async fn sync_plan_tier(app: tauri::AppHandle, tier: String) -> Result<plan::PlanStatus, String> {
    let store = app.state::<Store>();
    let parsed = plan::PlanTier::parse(&tier);
    store.set_plan_tier(parsed).map_err(|e| e.to_string())?;
    store.get_plan_status().map_err(|e| e.to_string())
}

#[tauri::command]
async fn set_usage_bonus(app: tauri::AppHandle, bonus: u64) -> Result<plan::PlanStatus, String> {
    let store = app.state::<Store>();
    require_owner(&store)?;
    store.set_usage_bonus(bonus).map_err(|e| e.to_string())?;
    store.get_plan_status().map_err(|e| e.to_string())
}

#[tauri::command]
async fn adjust_usage(app: tauri::AppHandle, delta: i64) -> Result<plan::PlanStatus, String> {
    let store = app.state::<Store>();
    require_owner(&store)?;
    store.adjust_usage(delta).map_err(|e| e.to_string())?;
    store.get_plan_status().map_err(|e| e.to_string())
}

#[tauri::command]
async fn set_words_used(app: tauri::AppHandle, words: u64) -> Result<plan::PlanStatus, String> {
    let store = app.state::<Store>();
    require_owner(&store)?;
    let current = store.words_this_week().map_err(|e| e.to_string())?;
    let delta = words as i64 - current as i64;
    store.adjust_usage(delta).map_err(|e| e.to_string())?;
    store.get_plan_status().map_err(|e| e.to_string())
}

#[tauri::command]
async fn open_settings_page(app: tauri::AppHandle) -> Result<(), String> {
    open_window(&app, "settings", "MaxSpeech", 935, 612);
    let _ = app.emit("navigate-page", "settings");
    Ok(())
}

#[tauri::command]
async fn open_plans_modal(app: tauri::AppHandle) -> Result<(), String> {
    open_window(&app, "settings", "MaxSpeech", 935, 612);
    let _ = app.emit("open-plans", ());
    Ok(())
}

/// Clip overlay HWND to a capsule, or drop the clip for toast/limit chrome.
#[tauri::command]
fn set_overlay_pill_clip(app: tauri::AppHandle, apply: bool) -> Result<(), String> {
    if let Some(w) = app.get_webview_window("overlay") {
        if apply {
            overlay_win::apply_pill_region(&w);
        } else {
            overlay_win::clear_pill_region(&w);
        }
    }
    Ok(())
}

/// Overlay ✓ (toggle mode): finish and paste into the window dictated into.
#[tauri::command]
fn overlay_finish(app: tauri::AppHandle) {
    pipeline::refocus_session_window(&app);
    pipeline::stop_dictation(&app);
}

#[tauri::command]
fn overlay_cancel(app: tauri::AppHandle) {
    pipeline::refocus_session_window(&app);
    pipeline::cancel_dictation(&app);
}

/// Park the overlay off-screen in one main-thread step (no white dismiss flash).
#[tauri::command]
fn park_overlay_idle(app: tauri::AppHandle) -> Result<(), String> {
    if let Some(w) = app.get_webview_window("overlay") {
        overlay_win::park_idle(&w);
    }
    Ok(())
}

/// Click-through toggle that never leaves the overlay `WS_EX_LAYERED`.
/// The UI must use this instead of `setIgnoreCursorEvents`, which layers the
/// HWND and makes every transparent pixel composite as opaque white.
#[tauri::command]
fn set_overlay_click_through(app: tauri::AppHandle, enabled: bool) -> Result<(), String> {
    if let Some(w) = app.get_webview_window("overlay") {
        overlay_win::set_click_through(&w, enabled);
    }
    Ok(())
}

/// Preview the custom dictation cue at the given volume (or saved setting).
#[tauri::command]
async fn preview_sound_cue(app: tauri::AppHandle, volume: Option<String>) -> Result<(), String> {
    let store = app.state::<Store>();
    let label = volume.or_else(|| {
        store
            .get_setting("sound_cue_volume")
            .ok()
            .flatten()
    });
    let vol = sound::volume_from_setting(label.as_deref());
    sound::play_cue(sound::CueKind::Start, vol, pipeline::follows_system_volume(&store));
    Ok(())
}

/// Re-transcribe a recent local recording. Types into the focused app when it
/// isn't MaxSpeech; otherwise copies to the clipboard (injecting into our own
/// WebView scrolls the history list via Space key events).
#[tauri::command]
async fn remake_dictation(app: tauri::AppHandle, id: i64) -> Result<String, String> {
    match remake_core(&app, id, None, false).await {
        Ok((text, _)) => Ok(text),
        Err(e) => {
            pipeline::recovery::notify(&app, "retry_failed", &e);
            Err(e)
        }
    }
}

/// Re-transcribe a saved recording and put the text where the user was dictating.
/// `auto_target` is the exe that had focus during the original dictation plus the paste
/// epoch at failure (auto-retry): if focus moved elsewhere, or the user dictated again,
/// the text goes to the clipboard instead of a random app or a newer dictation.
/// Returns the text and whether it was pasted.
async fn remake_core(
    app: &tauri::AppHandle,
    id: i64,
    auto_target: Option<(&str, u64)>,
    copy_only: bool,
) -> Result<(String, bool), String> {
    let store = app.state::<Store>();
    let entry = store
        .get_history_by_id(id)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| i18n::t("retry_missing"))?;

    if !entry.can_remake {
        return Err(i18n::t("rt_recent"));
    }
    let wav_path = entry
        .recording_path
        .clone()
        .ok_or_else(|| i18n::t("retry_no_audio"))?;

    let (language, hints) = stt_language_from_store(&store);
    let dict_terms: Vec<String> = store
        .get_dictionary()
        .unwrap_or_default()
        .into_iter()
        .map(|w| w.word)
        .collect();
    let keyterms = stt::deepgram::merge_keyterms(dict_terms.clone());
    // On-device mode keeps the recording on this machine, same as the live dictation path.
    let local_only = store.fast_speech_allowed()
        && (store.is_local_account()
            || store.get_setting("use_local_model").ok().flatten().as_deref() == Some("true"))
        && local_stt::usable(std::slice::from_ref(&language));
    let text = if local_only {
        let pcm = recording::read_wav_i16(std::path::Path::new(&wav_path)).map_err(|e| e.to_string())?;
        local_stt::transcribe(pcm).await?.trim().to_string()
    } else {
        let wav = std::fs::read(&wav_path).map_err(|_| i18n::t("retry_no_audio"))?;
        stt::batch::transcribe_take(&wav, &language, &hints, &keyterms)
            .await
            .map_err(|e| {
                log::warn!("Retranscribe failed: {e}");
                i18n::t("retry_unreachable")
            })?
            .text
            .trim()
            .to_string()
    };
    if text.is_empty() {
        return Err(i18n::t("retry_no_words"));
    }

    let expanded = pipeline::vocab::expand_macros(&text, &store, language.starts_with("en"), &[]);

    let ai_enhance = store
        .get_setting("ai_enhance")
        .ok()
        .flatten()
        .map(|v| v != "false")
        .unwrap_or(true);

    let multilingual = language == "multi" || pipeline::tone::has_non_latin_script(&expanded);
    let fg = context::get_foreground_app();
    let tone_name = fg
        .as_ref()
        .and_then(|a| pipeline::tone::get_tone_for_app(a, &store))
        .unwrap_or_else(|| "default".to_string());
    let corrected = pipeline::tone::local_cleanup(
        &expanded,
        &tone_name,
        language.starts_with("en") && !multilingual,
    );

    let mut output = if ai_enhance && expanded.split_whitespace().count() >= 3 {
        let title = fg.as_ref().map(|a| a.title.clone()).unwrap_or_default();
        let app_name = fg
            .as_ref()
            .map(|a| context::friendly_app_name(&a.exe))
            .unwrap_or_default();
        let cleanup_level = pipeline::tone::cleanup_level(&store);
        let system = pipeline::tone::cleanup_system_prompt_chat(&pipeline::tone::CleanupContext {
            tone: &tone_name,
            level: &cleanup_level,
            app_name: &app_name,
            window_title: &title,
            dictionary: &dict_terms,
            multilingual,
        });
        let input = format!("<t>{}</t>", pipeline::lists::format_lists(expanded.trim()));
        match pipeline::openai_llm::polish(
            &system,
            &input,
            pipeline::tone::cleanup_timeout(&expanded),
        )
        .await
        {
            Ok(reply) => {
                let reply = reply.replace("<t>", "").replace("</t>", "").trim().to_string();
                if pipeline::tone::looks_like_edit(&expanded, &reply)
                    && pipeline::lists::keeps_numbering(&corrected, &reply)
                {
                    reply
                } else {
                    corrected
                }
            }
            Err(_) => corrected,
        }
    } else {
        corrected
    };

    output = pipeline::tone::scrub_profanity(&output);

    let trailing = store
        .get_setting("trailing_space")
        .ok()
        .flatten()
        .map(|v| v != "false")
        .unwrap_or(true);
    if trailing && !output.is_empty() && !output.ends_with(' ') {
        output.push(' ');
    }

    let saved = output.trim_end().to_string();
    let _ = store.update_history_text(id, &saved);

    let fg_is_self = fg
        .as_ref()
        .map(|a| {
            let exe = a.exe.to_lowercase();
            exe.contains("maxspeech")
        })
        .unwrap_or(true);

    let target_moved = auto_target.is_some_and(|(t, epoch)| {
        !fg.as_ref().is_some_and(|a| a.exe.eq_ignore_ascii_case(t))
            || pipeline::dictation_moved_on(app, epoch)
    });
    if fg_is_self || target_moved || copy_only {
        // Clicking Remake focuses MaxSpeech — don't type into the WebView.
        inject::copy_text(&saved).map_err(|e| e.to_string())?;
        return Ok((saved, false));
    } else {
        tokio::time::sleep(std::time::Duration::from_millis(350)).await;
        let inserted = inject::inject_text(&output).map_err(|e| e.to_string())?;
        let pipeline_state = app.state::<pipeline::PipelineState>();
        *pipeline_state.last_insertion.lock().unwrap() = Some(inserted);
    }
    Ok((saved, true))
}

/// History edits may change meaning, so they must not teach future dictation vocabulary.
#[tauri::command]
async fn update_history_text(
    app: tauri::AppHandle,
    id: i64,
    text: String,
) -> Result<String, String> {
    let store = app.state::<Store>();
    let entry = store
        .get_history_by_id(id)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| i18n::t("retry_missing"))?;
    let cleaned = pipeline::tone::scrub_profanity(text.trim());
    store
        .update_history_text(id, &cleaned)
        .map_err(|e| e.to_string())?;
    if corrections::enabled(&store) && entry.status.is_none() {
        let recording = entry.recording_path.as_deref();
        if let Err(e) = corrections::save(&corrections::dir(), id, &entry.text, &cleaned, &entry.app_name, recording) {
            log::warn!("Could not keep a correction: {e}");
        }
    }
    Ok(cleaned)
}

#[tauri::command]
fn corrections_count() -> usize {
    corrections::ids(&corrections::dir()).len()
}

#[tauri::command]
fn corrections_delete_all() -> Result<(), String> {
    let dir = corrections::dir();
    if dir.exists() {
        std::fs::remove_dir_all(dir).map_err(|e| e.to_string())?;
    }
    Ok(())
}

/// Enable launch-at-startup on first run only when the preference was never set.
/// If the user previously chose off (`launch_at_startup=false`), leave it disabled.
fn ensure_default_autostart(app: &tauri::AppHandle) {
    use tauri_plugin_autostart::ManagerExt;
    let store = app.state::<Store>();
    let pref = store
        .get_setting("launch_at_startup")
        .ok()
        .flatten()
        .map(|v| v.trim().to_ascii_lowercase());
    let launcher = app.autolaunch();
    match pref.as_deref() {
        Some("false") | Some("0") | Some("off") | Some("no") => {
            let _ = launcher.disable();
        }
        Some("true") | Some("1") | Some("on") | Some("yes") => {
            let _ = launcher.enable();
        }
        _ => {
            // Unset → default ON for fresh installs.
            if launcher.enable().is_ok() {
                let _ = store.set_setting("launch_at_startup", "true");
            }
        }
    }
}

fn main() {
    install_panic_hook();
    ensure_logs_dir();
    append_session_log(&format!(
        "Process starting (pid={})",
        std::process::id()
    ));
    ensure_logs_dir();
    if !std::env::args().any(|a| a == "--autostart") {
        window_asked("app start");
    }
    #[cfg(windows)]
    keep_hidden_pages_running();
    // Must run before WebView2 / single-instance — the helper is a renamed
    // copy of this exe and must not open the tray app.
    win_update::run_if_reinstaller();

    if std::env::args().any(|a| a == "--diagnose") {
        match write_diagnose_report() {
            Ok(path) => {
                // Prefer opening the report over a blocking MessageBox so
                // scripted installs / support sessions don't hang.
                #[cfg(windows)]
                {
                    use std::os::windows::ffi::OsStrExt;
                    use windows::core::PCWSTR;
                    use windows::Win32::UI::WindowsAndMessaging::MessageBoxW;
                    use windows::Win32::UI::WindowsAndMessaging::{MB_ICONINFORMATION, MB_OK};
                    let msg = format!(
                        "Wrote diagnostics to:\n{}\n\nClick OK to close.",
                        path.display()
                    );
                    let to_wide = |s: &str| {
                        std::ffi::OsStr::new(s)
                            .encode_wide()
                            .chain(std::iter::once(0))
                            .collect::<Vec<u16>>()
                    };
                    let t = to_wide("MaxSpeech diagnose");
                    let m = to_wide(&msg);
                    unsafe {
                        let _ = MessageBoxW(
                            None,
                            PCWSTR(m.as_ptr()),
                            PCWSTR(t.as_ptr()),
                            MB_OK | MB_ICONINFORMATION,
                        );
                    }
                }
                #[cfg(not(windows))]
                {
                    println!("Wrote diagnostics to {}", path.display());
                }
            }
            Err(e) => show_native_error("MaxSpeech diagnose failed", &e),
        }
        return;
    }

    if let Err(e) = preflight_webview2() {
        append_crash_log(&format!("WebView2 preflight failed: {e}"));
        show_native_error("MaxSpeech needs WebView2", &e);
        return;
    }

    let store = match Store::new() {
        Ok(s) => s,
        Err(e) => {
            append_crash_log(&format!("Store init failed: {e}"));
            show_native_error(
                "MaxSpeech cannot start",
                &format!("{e}\n\nLogs: {}", logs_dir().display()),
            );
            return;
        }
    };

    let log_plugin = tauri_plugin_log::Builder::new()
        .targets([
            tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Stdout),
            tauri_plugin_log::Target::new(tauri_plugin_log::TargetKind::Folder {
                path: logs_dir(),
                file_name: Some("maxspeech".into()),
            }),
        ])
        .level(log::LevelFilter::Info)
        .build();

    let app = match tauri::Builder::default()
        .plugin(log_plugin)
        .plugin(tauri_plugin_global_shortcut::Builder::new().build())
        .plugin(tauri_plugin_autostart::init(
            tauri_plugin_autostart::MacosLauncher::LaunchAgent,
            Some(vec!["--autostart"]),
        ))
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_process::init())
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            open_window(app, "settings", "MaxSpeech", 935, 612);
        }))
        .manage(store)
        .manage(pipeline::PipelineState::default())
        .invoke_handler(tauri::generate_handler![
            save_secret,
            has_secret,
            clear_secret,
            get_setting,
            i18n::get_app_language,
            set_setting,
            local_model_status,
            local_model_download,
            local_model_cancel,
            local_model_delete,
            list_microphones,
            get_microphone,
            set_microphone,
            test_microphone,
            typing_allowed,
            complete_onboarding,
            get_history,
            history_for_upload,
            import_cloud_history,
            delete_history,
            delete_history_many,
            clear_session,
            get_stats,
            get_dictionary,
            add_dict_word,
            delete_dict_word,
            get_macros,
            add_macro,
            delete_macro,
            get_app_profiles,
            update_app_profile,
            get_user_name,
            transcribe_file,
            export_transcription,
            get_hotkey,
            get_hotkey_mode,
            set_hotkey,
            set_hotkey_mode,
            get_plan_status,
            set_plan_tier,
            sync_plan_tier,
            set_usage_bonus,
            adjust_usage,
            set_words_used,
            open_settings_page,
            window_ready,
            open_plans_modal,
            set_overlay_pill_clip,
            park_overlay_idle,
            overlay_finish,
            overlay_cancel,
            set_overlay_click_through,
            preview_sound_cue,
            win_update::install_update,
            remake_dictation,
            update_history_text,
            corrections_count,
            corrections_delete_all,
            enhancer::enhancer_session,
            enhancer::enhancer_run,
            enhancer::enhancer_stop,
            enhancer::enhancer_close,
            enhancer::enhancer_replace,
            get_autocorrect_status,
            autocorrect_accept,
            autocorrect_dismiss,
            get_autocorrect_excluded,
            get_autocorrect_ignore,
            add_autocorrect_ignore,
            delete_autocorrect_ignore,
        ])
        .setup(|app| {
            // Versions before 0.5.41 could leave a retry clip here when a retry timed out.
            let _ = std::fs::remove_file(recording::recordings_dir().join("retry_tmp.wav"));
            let handle = app.handle().clone();
            i18n::apply(&handle);
            pipeline::vocab::purge_learned_junk(&handle.state::<Store>());
            let autocorrect_on = handle
                .state::<Store>()
                .get_setting("autocorrect_enabled")
                .ok()
                .flatten()
                .as_deref()
                == Some("true");
            if autocorrect_on {
                let h = handle.clone();
                tauri::async_runtime::spawn_blocking(move || autocorrect::set_enabled(&h, true));
            }
            log::info!(
                "MaxSpeech starting; data_dir={} webview2={:?}",
                store::data_dir(),
                webview2_runtime_version()
            );

            let menu = tray_menu(&handle)?;
            inject::set_restore_clipboard(
                handle.state::<Store>().get_setting("restore_clipboard").ok().flatten().as_deref()
                    == Some("true"),
            );

            let icon = match app.default_window_icon().cloned() {
                Some(i) => i,
                None => {
                    log::error!("Missing default window icon — continuing without tray");
                    let store = handle.state::<Store>();
                    if !store.is_onboarded() {
                        open_window(&handle, "onboarding", &i18n::t("win_welcome"), 560, 520);
                    } else {
                        open_window(&handle, "settings", "MaxSpeech", 935, 612);
                    }
                    hotkey::register_hotkeys(&handle);
                    return Ok(());
                }
            };

            match TrayIconBuilder::with_id("maxspeech-tray")
                .icon(icon)
                .menu(&menu)
                .tooltip(i18n::t("tray_tip"))
                .show_menu_on_left_click(false)
                .on_menu_event({
                    let handle = handle.clone();
                    move |app, event| match event.id().as_ref() {
                        "show" => open_main_window(app),
                        "copy_last" => {
                            // Recovery when a paste missed its field: newest finished dictation.
                            let last = handle
                                .state::<Store>()
                                .get_history("", 20, 0)
                                .unwrap_or_default()
                                .into_iter()
                                .find(|h| h.status.is_none() && !h.text.trim().is_empty());
                            if let Some(h) = last {
                                if let Err(e) = inject::copy_text(&h.text) {
                                    log::warn!("Copy last transcript failed: {e}");
                                }
                            }
                        }
                        "quit" => {
                            append_session_log("Quit chosen from tray menu");
                            app.exit(0);
                        }
                        _ => {}
                    }
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        open_main_window(tray.app_handle());
                    }
                })
                .build(app)
            {
                Ok(_tray) => {}
                Err(e) => {
                    log::error!("Tray icon failed (non-fatal): {e}");
                }
            }

            ensure_default_autostart(&handle);
            update_dock_icon(&handle);
            #[cfg(target_os = "macos")]
            mac::refresh_shortcut_keys();

            let store = handle.state::<Store>();
            let from_autostart = std::env::args().any(|a| a == "--autostart");
            if !store.is_onboarded() {
                open_window(&handle, "onboarding", &i18n::t("win_welcome"), 560, 520);
                let already = store
                    .get_setting("tray_tip_shown")
                    .ok()
                    .flatten()
                    .map(|v| v == "true")
                    .unwrap_or(false);
                if !already {
                    let _ = store.set_setting("tray_tip_shown", "true");
                    pipeline::recovery::notify(&handle, "note_running", &i18n::t("note_running_body"));
                }
            } else if from_autostart {
                let show_at_login = store
                    .get_setting("open_window_on_launch")
                    .ok()
                    .flatten()
                    .map(|v| v == "true")
                    .unwrap_or(false);
                if show_at_login {
                    open_window(&handle, "settings", "MaxSpeech", 935, 612);
                } else {
                    // Tray-only login: build the window hidden so opening it later is instant.
                    let warm = handle.clone();
                    let _ = handle.run_on_main_thread(move || warm_settings_window(&warm));
                }
            } else {
                open_window(&handle, "settings", "MaxSpeech", 935, 612);
            }

            hotkey::register_hotkeys(&handle);

            // Warm Deepgram TLS/DNS and the overlay WebView2 off the hotkey path.
            // The pill's page is loaded ahead so the first press does not create a
            // WebView2 while opening WASAPI.
            tauri::async_runtime::spawn(async move {
                stt::deepgram::prewarm().await;
            });
            // Local mode: load the speech model now, not on the first dictation (6-13 s).
            let load_model = local_models::installed()
                && handle.state::<Store>().get_setting("use_local_model").ok().flatten().as_deref() == Some("true");
            // Both need the processor the window is waiting for, so they come after it.
            let warm_ui = handle.clone();
            std::thread::spawn(move || {
                while window_opening() {
                    std::thread::sleep(std::time::Duration::from_millis(50));
                }
                let app = warm_ui.clone();
                let _ = warm_ui.run_on_main_thread(move || ensure_overlay_window(&app));
                if load_model {
                    local_stt::set_pinned(true);
                }
            });
            pipeline::keep_mic_ready(&handle);
            append_session_log("App ready (hotkeys + tray + overlay warming)");
            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                match window.label() {
                    "onboarding" => {
                        let store = window.app_handle().state::<Store>();
                        if !store.is_onboarded() {
                            api.prevent_close();
                            let _ = window.show();
                            let _ = window.set_focus();
                            append_session_log("Onboarding close blocked (not finished yet)");
                            return;
                        }
                        api.prevent_close();
                        let _ = window.hide();
                        update_dock_icon(window.app_handle());
                        append_session_log("Onboarding window hidden (app stays in tray)");
                    }
                    "settings" => {
                        api.prevent_close();
                        let _ = window.hide();
                        update_dock_icon(window.app_handle());
                        append_session_log("Main window hidden (app stays in tray)");
                    }
                    label => {
                        append_session_log(&format!("Window '{label}' close requested"));
                    }
                }
            }
        })
        .build(tauri::generate_context!())
    {
        Ok(app) => app,
        Err(e) => {
            let msg = format!(
                "MaxSpeech failed to start:\n{e}\n\nLogs: {}\n\n\
                 If WebView2 is missing, install it from:\n\
                 https://go.microsoft.com/fwlink/p/?LinkId=2124703",
                logs_dir().display()
            );
            append_crash_log(&msg);
            show_native_error("MaxSpeech failed to start", &msg);
            return;
        }
    };

    append_session_log(&format!(
        "App running — logs at {}",
        logs_dir().display()
    ));

    app.run(|_app, event| match event {
        tauri::RunEvent::ExitRequested { api, code, .. } => {
            if code.is_none() {
                append_session_log("Exit requested without code — staying in tray");
                api.prevent_exit();
            } else {
                append_session_log(&format!("Exit requested (code={code:?})"));
            }
        }
        // Clicking the app in the Dock or Finder while it runs.
        #[cfg(target_os = "macos")]
        tauri::RunEvent::Reopen { has_visible_windows, .. } => {
            log::info!("Reopened (visible windows: {has_visible_windows})");
            open_main_window(_app);
        }
        tauri::RunEvent::Exit => {
            append_session_log("App exited cleanly");
        }
        _ => {}
    });
}

/// Opens the app, or the first setup when it isn't finished.
fn open_main_window(app: &tauri::AppHandle) {
    if app.state::<Store>().is_onboarded() {
        open_window(app, "settings", "MaxSpeech", 935, 612);
    } else {
        open_window(app, "onboarding", &i18n::t("win_welcome"), 560, 520);
    }
}

/// macOS: in the Dock only while a window is open. An app in the Dock can't show the pill over
/// another app's full screen.
fn update_dock_icon(app: &tauri::AppHandle) {
    #[cfg(target_os = "macos")]
    {
        let open = ["settings", "onboarding"]
            .iter()
            .filter_map(|label| app.get_webview_window(label))
            .any(|w| w.is_visible().unwrap_or(false));
        let policy = if open { tauri::ActivationPolicy::Regular } else { tauri::ActivationPolicy::Accessory };
        if let Err(e) = app.set_activation_policy(policy) {
            log::warn!("Could not change the Dock icon: {e}");
        }
    }
    #[cfg(not(target_os = "macos"))]
    let _ = app;
}

fn tray_menu(app: &tauri::AppHandle) -> tauri::Result<Menu<tauri::Wry>> {
    let item = |id: &str, key: &str| MenuItem::with_id(app, id, i18n::t(key), true, None::<&str>);
    Menu::with_items(app, &[&item("show", "tray_open")?, &item("copy_last", "tray_copy")?, &item("quit", "tray_quit")?])
}

fn open_window(app: &tauri::AppHandle, label: &str, title: &str, width: u32, height: u32) {
    if label == "settings" {
        window_asked("reopened");
    }
    if let Some(w) = app.get_webview_window(label) {
        if label != "overlay" {
            let _ = w.set_background_color(Some(tauri::window::Color(0, 0, 0, 255)));
        }
        let _ = w.show();
        update_dock_icon(app);
        let _ = w.set_focus();
        return;
    }
    let mut builder = WebviewWindowBuilder::new(app, label, WebviewUrl::default())
        .title(title)
        .inner_size(width as f64, height as f64)
        .center();
    if label != "overlay" {
        builder = builder.background_color(tauri::window::Color(0, 0, 0, 255));
    }
    if label == "settings" {
        builder = own_title_bar(builder);
    }
    let built = builder.build();
    update_dock_icon(app);
    if let Err(e) = built {
        let msg = format!(
            "Could not open the {label} window:\n{e}\n\n\
             Logs: {}\n\n\
             Try installing/repairing WebView2:\n\
             https://go.microsoft.com/fwlink/p/?LinkId=2124703",
            logs_dir().display()
        );
        log::error!("{msg}");
        append_crash_log(&msg);
        show_native_error("MaxSpeech window error", &msg);
    }
}

/// The main window draws its own title bar (src/components/TitleBar.tsx). On macOS the system's
/// three buttons stay, on top of it.
fn own_title_bar<'a>(
    builder: WebviewWindowBuilder<'a, tauri::Wry, tauri::AppHandle>,
) -> WebviewWindowBuilder<'a, tauri::Wry, tauri::AppHandle> {
    #[cfg(target_os = "macos")]
    return builder.title_bar_style(tauri::TitleBarStyle::Overlay).hidden_title(true);
    #[cfg(not(target_os = "macos"))]
    builder.decorations(false)
}

fn warm_settings_window(app: &tauri::AppHandle) {
    if app.get_webview_window("settings").is_some() {
        return;
    }
    let built = own_title_bar(WebviewWindowBuilder::new(app, "settings", WebviewUrl::default()))
        .title("MaxSpeech")
        .inner_size(935.0, 612.0)
        .center()
        .visible(false)
        .background_color(tauri::window::Color(0, 0, 0, 255))
        .build();
    if let Err(e) = built {
        log::warn!("Could not pre-build settings window: {e}");
    }
}

/// Create the listening overlay on demand. Startup queues this on the next UI
/// tick so the first hotkey does not have to boot WebView2. If it is still
/// missing, `show_overlay_fast` creates it *after* mic + Deepgram have started.
pub(crate) fn ensure_overlay_window(app: &tauri::AppHandle) {
    if app.get_webview_window("overlay").is_some() {
        return;
    }
    let builder = WebviewWindowBuilder::new(app, "overlay", WebviewUrl::App("index.html?window=overlay".into()))
        .title("MaxSpeech Overlay")
        .inner_size(overlay_win::PILL_W, overlay_win::PILL_H)
        .decorations(false)
        .transparent(true)
        .always_on_top(true)
        .skip_taskbar(true)
        .resizable(false)
        .visible(false)
        .shadow(false)
        .background_color(tauri::window::Color(18, 18, 18, 0));
    // Like WS_EX_NOACTIVATE: the pill never takes the keyboard, and its buttons work on the first
    // click. macOS also pauses pages it thinks are hidden, and the idle pill is parked off-screen.
    #[cfg(target_os = "macos")]
    let builder = builder
        .focusable(false)
        .accept_first_mouse(true)
        .background_throttling(tauri::utils::config::BackgroundThrottlingPolicy::Disabled);
    match builder.build() {
        Ok(w) => {
            overlay_win::park_idle(&w);
            tauri::async_runtime::spawn(async {
                stt::deepgram::prewarm().await;
            });
        }
        Err(e) => log::warn!("Could not create overlay window: {e}"),
    }
}
