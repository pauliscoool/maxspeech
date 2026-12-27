//! The text around the user's cursor, read through Windows' accessibility interface. Only for the
//! two switches that say so in Settings; what is read stays in memory on this computer.
//! Never a password field, a password manager or MaxSpeech itself.

use windows::core::Interface;
use windows::Win32::Foundation::HWND;
use windows::Win32::System::Com::{CoCreateInstance, CoInitializeEx, CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED};
use windows::Win32::UI::Accessibility::{
    CUIAutomation8, IUIAutomation, IUIAutomation2, IUIAutomationElement, IUIAutomationTextPattern,
    IUIAutomationTextRange, IUIAutomationValuePattern, TextPatternRangeEndpoint_End, TextPatternRangeEndpoint_Start,
    TextUnit_Character, UIA_TextPatternId, UIA_ValuePatternId,
};
use windows::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};

use crate::context::{exe_of, foreground_hwnd, get_foreground_app};

/// An app that doesn't answer is skipped, not waited for.
const TIMEOUT_MS: u32 = 800;
/// A browser only starts to describe its page once somebody asks, so the first look finds nothing.
const LOOKS: usize = 3;
const LOOK_AGAIN: std::time::Duration = std::time::Duration::from_millis(400);
/// How far up from the cursor to look for the page or document it is in.
const MAX_PARENTS: usize = 40;
/// Longest text taken from the page.
const PAGE_CHARS: i32 = 6_000;

pub struct Field {
    automation: IUIAutomation2,
    element: IUIAutomationElement,
}

impl Field {
    /// The field the cursor is in. Call from a thread of its own: another app has to answer.
    pub fn focused() -> Option<Self> {
        if in_front_is_us() || off_limits(&get_foreground_app()?.exe) {
            return None;
        }
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let automation: IUIAutomation2 = CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER).ok()?;
            let _ = automation.SetConnectionTimeout(TIMEOUT_MS);
            let _ = automation.SetTransactionTimeout(TIMEOUT_MS);
            let element = automation.GetFocusedElement().ok()?;
            // Asked of the field itself: the user may have changed windows a moment ago.
            if off_limits(&exe_of(element.CurrentProcessId().ok()? as u32)) {
                return None;
            }
            Self { automation, element }.readable()
        }
    }

    /// Unknown counts as a password field.
    fn readable(self) -> Option<Self> {
        unsafe { self.element.CurrentIsPassword() }.is_ok_and(|p| !p.as_bool()).then_some(self)
    }

    /// Is the cursor still in this field?
    pub fn has_focus(&self) -> bool {
        unsafe {
            self.automation
                .GetFocusedElement()
                .and_then(|now| self.automation.cast::<IUIAutomation>()?.CompareElements(&self.element, &now))
                .is_ok_and(|same| same.as_bool())
        }
    }

    /// Up to `before` characters in front of the cursor and `after` behind it.
    pub fn around_cursor(&self, before: i32, after: i32) -> Option<String> {
        unsafe {
            if let Some(range) = text_pattern(&self.element).and_then(|p| cursor(&p)) {
                range.MoveEndpointByUnit(TextPatternRangeEndpoint_Start, TextUnit_Character, -before).ok()?;
                range.MoveEndpointByUnit(TextPatternRangeEndpoint_End, TextUnit_Character, after).ok()?;
                return range.GetText(before + after + 1_000).ok().map(|t| t.to_string());
            }
            let value: IUIAutomationValuePattern = self.element.GetCurrentPattern(UIA_ValuePatternId).ok()?.cast().ok()?;
            let text = value.CurrentValue().ok()?.to_string();
            let skip = text.chars().count().saturating_sub((before + after) as usize);
            Some(text.chars().skip(skip).collect())
        }
    }

    /// The part of the page or document around the field that is on screen.
    pub fn page(&self) -> Option<String> {
        unsafe {
            let walker = self.automation.ControlViewWalker().ok()?;
            let mut element = self.element.clone();
            for _ in 0..MAX_PARENTS {
                element = walker.GetParentElement(&element).ok()?;
                let Some(pattern) = text_pattern(&element) else { continue };
                let ranges = pattern.GetVisibleRanges().ok()?;
                let mut text = String::new();
                for i in 0..ranges.Length().ok()? {
                    let left = PAGE_CHARS - text.chars().count() as i32;
                    if left <= 0 {
                        break;
                    }
                    if let Ok(part) = ranges.GetElement(i).and_then(|r| r.GetText(left)) {
                        text.push_str(&part.to_string());
                        text.push('\n');
                    }
                }
                return Some(text);
            }
            None
        }
    }
}

unsafe fn text_pattern(element: &IUIAutomationElement) -> Option<IUIAutomationTextPattern> {
    unsafe { element.GetCurrentPattern(UIA_TextPatternId).ok()?.cast().ok() }
}

unsafe fn cursor(pattern: &IUIAutomationTextPattern) -> Option<IUIAutomationTextRange> {
    unsafe { pattern.GetSelection().ok()?.GetElement(0).ok()?.Clone().ok() }
}

/// A password manager, or a program Windows won't name.
fn off_limits(exe: &str) -> bool {
    exe.is_empty() || crate::autocorrect::PASSWORD_APPS.contains(&exe)
}

fn in_front_is_us() -> bool {
    let mut pid = 0u32;
    unsafe {
        let window: HWND = GetForegroundWindow();
        GetWindowThreadProcessId(window, Some(&mut pid));
    }
    pid == std::process::id()
}

/// Names near the cursor in `window`, for spelling what is about to be said. Blocking.
pub fn names_near_cursor(window: isize, title: &str) -> Vec<String> {
    for look in 0..LOOKS {
        if look > 0 {
            std::thread::sleep(LOOK_AGAIN);
        }
        let field = Field::focused();
        if foreground_hwnd() != window {
            break;
        }
        let Some(field) = field else { continue };
        let near = field.around_cursor(1_500, 500).unwrap_or_default();
        let names = crate::pipeline::names::names_in(&format!("{near}\n{title}\n{}", field.page().unwrap_or_default()));
        if !names.is_empty() {
            return names;
        }
    }
    Vec::new()
}

#[cfg(test)]
mod tests {
    #[test]
    fn password_managers_and_unknown_programs_are_off_limits() {
        assert!(super::off_limits("keepass.exe") && super::off_limits(""));
        assert!(!super::off_limits("notepad.exe"));
        assert_ne!(super::exe_of(std::process::id()), "", "a running program has a name");
        assert_eq!(super::exe_of(u32::MAX), "");
    }

    /// Prints what is read from the field that is in front now.
    #[test]
    #[ignore]
    fn read_the_field_in_front() {
        let started = std::time::Instant::now();
        let names = super::names_near_cursor(super::foreground_hwnd(), "");
        println!("NAMES {names:?} in {} ms", started.elapsed().as_millis());
        println!("FIELD {:?}", super::Field::focused().and_then(|f| f.around_cursor(80, 80)));
    }
}
