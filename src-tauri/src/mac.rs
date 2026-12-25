//! The macOS system calls the rest of the app needs: frontmost app, permission to type,
//! shortcut keys, and a pill that floats without taking the keyboard.

use std::ffi::c_void;
use std::sync::atomic::{AtomicU16, Ordering};

use core_foundation::base::{CFType, CFTypeRef, TCFType};
use core_foundation::boolean::CFBoolean;
use core_foundation::data::{CFDataGetBytePtr, CFDataRef};
use core_foundation::dictionary::{CFDictionary, CFDictionaryRef};
use core_foundation::string::{CFString, CFStringRef};
use objc2::rc::autoreleasepool;
use objc2::MainThreadMarker;
use objc2_app_kit::{
    NSApplicationActivationOptions, NSRunningApplication, NSStatusWindowLevel, NSWindow,
    NSWindowCollectionBehavior, NSWorkspace,
};
use objc2_foundation::NSLocale;
use tauri::WebviewWindow;

use crate::context::ForegroundApp;

#[link(name = "ApplicationServices", kind = "framework")]
extern "C" {
    static kAXTrustedCheckOptionPrompt: CFStringRef;
    fn AXIsProcessTrustedWithOptions(options: CFDictionaryRef) -> u8;
    fn AXUIElementCreateApplication(pid: i32) -> CFTypeRef;
    fn AXUIElementSetMessagingTimeout(element: CFTypeRef, seconds: f32) -> i32;
    fn AXUIElementCopyAttributeValue(element: CFTypeRef, attribute: CFStringRef, value: *mut CFTypeRef) -> i32;
    fn CGEventSourceFlagsState(state: i32) -> u64;
}

#[link(name = "Carbon", kind = "framework")]
extern "C" {
    static kTISPropertyUnicodeKeyLayoutData: CFStringRef;
    fn TISCopyCurrentASCIICapableKeyboardLayoutInputSource() -> CFTypeRef;
    fn TISGetInputSourceProperty(source: CFTypeRef, key: CFStringRef) -> CFDataRef;
    fn LMGetKbdType() -> u8;
    fn UCKeyTranslate(
        layout: *const c_void,
        key: u16,
        action: u16,
        modifiers: u32,
        keyboard: u32,
        options: u32,
        dead_keys: *mut u32,
        max: usize,
        len: *mut usize,
        out: *mut u16,
    ) -> i32;
}

/// May MaxSpeech paste into other apps (Privacy & Security, Accessibility)?
/// `ask` lets macOS show its own prompt when the answer is no.
pub fn typing_allowed(ask: bool) -> bool {
    unsafe {
        let key = CFString::wrap_under_get_rule(kAXTrustedCheckOptionPrompt);
        let options = CFDictionary::from_CFType_pairs(&[(key.as_CFType(), CFBoolean::from(ask).as_CFType())]);
        AXIsProcessTrustedWithOptions(options.as_concrete_TypeRef()) != 0
    }
}

/// Process id of the app in front, 0 when unknown.
pub fn frontmost_pid() -> isize {
    autoreleasepool(|_| {
        NSWorkspace::sharedWorkspace().frontmostApplication().map_or(0, |a| a.processIdentifier() as isize)
    })
}

pub fn frontmost_app() -> Option<ForegroundApp> {
    autoreleasepool(|_| {
        let app = NSWorkspace::sharedWorkspace().frontmostApplication()?;
        // The bundle's file name stays "Mail.app" in every system language; the shown name doesn't.
        let exe = app
            .bundleURL()
            .and_then(|u| u.lastPathComponent())
            .map(|n| n.to_string())
            .or_else(|| app.localizedName().map(|n| format!("{n}.app")))?
            .to_lowercase();
        Some(ForegroundApp { exe, title: window_title(app.processIdentifier()).unwrap_or_default() })
    })
}

/// Title of the app's focused window. Needs the same permission as typing; None without it.
fn window_title(pid: i32) -> Option<String> {
    unsafe {
        let app = CFType::wrap_under_create_rule(AXUIElementCreateApplication(pid));
        // A hung app must not hold up the dictation.
        AXUIElementSetMessagingTimeout(app.as_CFTypeRef(), 0.15);
        let window = attribute(&app, "AXFocusedWindow")?;
        AXUIElementSetMessagingTimeout(window.as_CFTypeRef(), 0.15);
        attribute(&window, "AXTitle")?.downcast::<CFString>().map(|s| s.to_string())
    }
}

unsafe fn attribute(element: &CFType, name: &str) -> Option<CFType> {
    let mut value: CFTypeRef = std::ptr::null();
    let status = AXUIElementCopyAttributeValue(
        element.as_CFTypeRef(),
        CFString::new(name).as_concrete_TypeRef(),
        &mut value,
    );
    (status == 0 && !value.is_null()).then(|| CFType::wrap_under_create_rule(value))
}

/// Give the keyboard back to the app that was in front.
pub fn activate(pid: isize) {
    autoreleasepool(|_| {
        if let Some(app) = NSRunningApplication::runningApplicationWithProcessIdentifier(pid as i32) {
            app.activateWithOptions(NSApplicationActivationOptions::empty());
        }
    });
}

/// Is Shift, Control, Option or Command physically held?
pub fn modifier_down() -> bool {
    const HARDWARE: i32 = 1;
    const SHIFT_CONTROL_OPTION_COMMAND: u64 = 0x1E_0000;
    unsafe { CGEventSourceFlagsState(HARDWARE) & SHIFT_CONTROL_OPTION_COMMAND != 0 }
}

const LETTERS: [char; 3] = ['a', 'c', 'v'];
const NO_KEY: u16 = u16::MAX;
static KEYS: [AtomicU16; 3] = [const { AtomicU16::new(NO_KEY) }; 3];

/// Key that types `letter` on this keyboard, as last seen by [`refresh_shortcut_keys`].
pub fn shortcut_key(letter: char) -> Option<u16> {
    let i = LETTERS.iter().position(|l| *l == letter)?;
    Some(KEYS[i].load(Ordering::Relaxed)).filter(|k| *k != NO_KEY)
}

/// Look up the ⌘A/C/V keys. macOS kills an app that reads the keyboard layout off the main
/// thread, so the paste worker uses what was found here. The Latin layout is asked for: on a
/// Russian one no key types "v", and on a French one the US "a" key would be ⌘Q.
pub fn refresh_shortcut_keys() {
    if MainThreadMarker::new().is_none() {
        return;
    }
    unsafe {
        let source = TISCopyCurrentASCIICapableKeyboardLayoutInputSource();
        if source.is_null() {
            return;
        }
        let source = CFType::wrap_under_create_rule(source);
        let data = TISGetInputSourceProperty(source.as_CFTypeRef(), kTISPropertyUnicodeKeyLayoutData);
        if data.is_null() {
            return;
        }
        let layout = CFDataGetBytePtr(data).cast::<c_void>();
        for (i, letter) in LETTERS.iter().enumerate() {
            if let Some(key) = (0..128).find(|k| typed_by(layout, *k) == Some(*letter as u16)) {
                KEYS[i].store(key, Ordering::Relaxed);
            }
        }
    }
}

unsafe fn typed_by(layout: *const c_void, key: u16) -> Option<u16> {
    const DISPLAY: u16 = 3;
    const NO_DEAD_KEYS: u32 = 1;
    let (mut dead_keys, mut len, mut out) = (0u32, 0usize, [0u16; 4]);
    let status = UCKeyTranslate(
        layout,
        key,
        DISPLAY,
        0,
        LMGetKbdType() as u32,
        NO_DEAD_KEYS,
        &mut dead_keys,
        out.len(),
        &mut len,
        out.as_mut_ptr(),
    );
    (status == 0 && len == 1).then_some(out[0])
}

/// First language in System Settings, e.g. "de-DE". Apps get no LANG on macOS.
pub fn system_language() -> String {
    autoreleasepool(|_| NSLocale::preferredLanguages().firstObject().map(|l| l.to_string()).unwrap_or_default())
}

/// Show `w` above everything, on every desktop and over full-screen apps, without activating us.
pub fn float_over_everything(w: &WebviewWindow) {
    if MainThreadMarker::new().is_none() {
        return;
    }
    let Ok(window) = w.ns_window() else { return };
    let window: &NSWindow = unsafe { &*window.cast() };
    window.setCollectionBehavior(
        NSWindowCollectionBehavior::CanJoinAllSpaces
            | NSWindowCollectionBehavior::FullScreenAuxiliary
            | NSWindowCollectionBehavior::Stationary
            | NSWindowCollectionBehavior::IgnoresCycle,
    );
    window.setLevel(NSStatusWindowLevel);
    window.orderFrontRegardless();
}
