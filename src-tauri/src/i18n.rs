//! Text for notifications, the tray and error messages, from the same files the UI uses
//! (src/locales). The setting `ui_language` holds a code, or nothing for "same as Windows".

use crate::store::Store;
use std::collections::HashMap;
use std::sync::{LazyLock, RwLock};
use tauri::{Emitter, Manager};

type Texts = HashMap<String, String>;

macro_rules! languages {
    ($($code:literal),*) => {
        &[$(($code, include_str!(concat!("../../src/locales/", $code, ".json")))),*]
    };
}

/// Same list as `APP_LANGUAGES` in src/lib/i18n.ts.
const LANGUAGES: &[(&str, &str)] = languages!(
    "en", "es", "zh", "hi", "ar", "fr", "pt", "ru", "de", "ja", "ko", "it", "tr", "vi", "pl", "uk", "nl", "id", "th",
    "bg"
);

static TEXTS: LazyLock<RwLock<Texts>> = LazyLock::new(|| RwLock::new(parse("en")));

/// The texts are written for Windows. Same list as `MAC_WORDS` in src/lib/i18n.ts.
fn for_mac(text: String) -> String {
    [("Ctrl+V", "⌘V"), ("Windows", "macOS"), ("PC", "Mac"), (" pc", " Mac"), ("ПК", "Mac"), ("พีซี", " Mac "), ("the tray", "the menu bar")]
        .iter()
        .fold(text, |t, (from, to)| t.replace(from, to))
}

fn parse(code: &str) -> Texts {
    let json = LANGUAGES.iter().find(|(c, _)| *c == code).unwrap_or(&LANGUAGES[0]).1;
    let texts: Texts = serde_json::from_str(json).expect("src/locales is checked by the test below");
    if cfg!(target_os = "macos") {
        return texts.into_iter().map(|(k, v)| (k, for_mac(v))).collect();
    }
    texts
}

/// Windows' display language, e.g. "de-DE". Empty when unknown.
#[cfg(windows)]
fn system_language() -> String {
    use windows::core::PWSTR;
    use windows::Win32::Globalization::{GetUserPreferredUILanguages, MUI_LANGUAGE_NAME};
    let mut count = 0u32;
    let mut buf = [0u16; 512];
    let mut len = buf.len() as u32;
    // The buffer gets NUL-separated names, first choice first.
    match unsafe { GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &mut count, Some(PWSTR(buf.as_mut_ptr())), &mut len) } {
        Ok(()) => String::from_utf16_lossy(buf.split(|c| *c == 0).next().unwrap_or_default()),
        Err(e) => {
            log::warn!("Could not read the Windows language: {e}");
            String::new()
        }
    }
}

#[cfg(target_os = "macos")]
use crate::mac::system_language;

#[cfg(not(any(windows, target_os = "macos")))]
fn system_language() -> String {
    std::env::var("LANG").unwrap_or_default().replace('_', "-")
}

fn current(app: &tauri::AppHandle) -> String {
    app.state::<Store>()
        .get_setting("ui_language")
        .ok()
        .flatten()
        .filter(|v| !v.is_empty())
        .unwrap_or_else(system_language)
}

#[tauri::command]
pub fn get_app_language(app: tauri::AppHandle) -> String {
    current(&app)
}

/// Use the saved language from now on. Called at startup and when the setting changes.
pub fn apply(app: &tauri::AppHandle) {
    let tag = current(app).to_lowercase();
    *TEXTS.write().unwrap() = parse(tag.split('-').next().unwrap_or_default());
    let _ = app.emit("app-language-changed", ());
}

pub fn t(key: &str) -> String {
    TEXTS.read().unwrap().get(key).cloned().unwrap_or_else(|| key.to_string())
}

/// [t] with `value` in place of {1}.
pub fn t1(key: &str, value: impl std::fmt::Display) -> String {
    t(key).replace("{1}", &value.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn placeholders(text: &str) -> Vec<&str> {
        let mut found: Vec<&str> = ["{1}", "{2}", "{3}"].into_iter().filter(|p| text.contains(p)).collect();
        found.sort_unstable();
        found
    }

    /// A line missing in one language would show nothing there, and a lost {1} would hide a number or a name.
    #[test]
    fn every_language_has_every_line_and_placeholder() {
        let en = parse("en");
        let mut problems = Vec::new();
        for (code, json) in LANGUAGES {
            let own: Texts = serde_json::from_str(json).unwrap_or_else(|e| panic!("{code}.json: {e}"));
            problems.extend(own.keys().filter(|k| !en.contains_key(*k)).map(|k| format!("{code}: unknown key {k}")));
            for (key, text) in &en {
                match own.get(key) {
                    None => problems.push(format!("{code}: {key} is missing")),
                    Some(v) if v.trim().is_empty() => problems.push(format!("{code}: {key} is empty")),
                    Some(v) if placeholders(v) != placeholders(text) => problems.push(format!("{code}: {key} placeholders: {v}")),
                    Some(_) => {}
                }
            }
        }
        assert!(problems.is_empty(), "{}", problems.join("\n"));

        // The picker offers exactly these languages.
        let ui = include_str!("../../src/lib/i18n.ts");
        let ui = ui.split_once("APP_LANGUAGES").unwrap().1.split_once("];").unwrap().0;
        let listed: Vec<&str> =
            ui.lines().filter_map(|l| l.strip_prefix("  [\"")).filter_map(|l| l.split('"').next()).collect();
        assert_eq!(listed, LANGUAGES.iter().map(|(c, _)| *c).collect::<Vec<_>>());
    }
}
