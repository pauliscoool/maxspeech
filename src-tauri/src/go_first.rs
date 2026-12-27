//! Runs MaxSpeech ahead of ordinary programs during a dictation. On a busy PC the speech model
//! took half as long again without it.

use std::sync::atomic::{AtomicUsize, Ordering};

static GOING_FIRST: AtomicUsize = AtomicUsize::new(0);

/// MaxSpeech goes first for as long as one of these lives.
pub struct GoFirst;

impl GoFirst {
    pub fn new() -> Self {
        if GOING_FIRST.fetch_add(1, Ordering::SeqCst) == 0 {
            apply(true);
        }
        Self
    }
}

impl Drop for GoFirst {
    fn drop(&mut self) {
        if GOING_FIRST.fetch_sub(1, Ordering::SeqCst) == 1 {
            apply(false);
        }
    }
}

#[cfg(windows)]
fn apply(first: bool) {
    use windows::Win32::System::Threading::*;
    let class = if first { ABOVE_NORMAL_PRIORITY_CLASS } else { NORMAL_PRIORITY_CLASS };
    let throttling = PROCESS_POWER_THROTTLING_STATE {
        Version: PROCESS_POWER_THROTTLING_CURRENT_VERSION,
        // Ours to decide and off, or left to Windows.
        ControlMask: if first { PROCESS_POWER_THROTTLING_EXECUTION_SPEED } else { 0 },
        StateMask: 0,
    };
    let done = unsafe {
        SetPriorityClass(GetCurrentProcess(), class).and_then(|_| {
            SetProcessInformation(
                GetCurrentProcess(),
                ProcessPowerThrottling,
                &throttling as *const _ as *const _,
                std::mem::size_of_val(&throttling) as u32,
            )
        })
    };
    if let Err(e) = done {
        log::warn!("Could not change the priority: {e}");
    }
}

#[cfg(not(windows))]
fn apply(_first: bool) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(windows)]
    #[test]
    fn goes_first_only_while_someone_waits() {
        use windows::Win32::System::Threading::*;
        let class = || unsafe { GetPriorityClass(GetCurrentProcess()) };
        let dictation = GoFirst::new();
        let next = GoFirst::new();
        assert_eq!(class(), ABOVE_NORMAL_PRIORITY_CLASS.0);
        drop(dictation);
        assert_eq!(class(), ABOVE_NORMAL_PRIORITY_CLASS.0, "the next one has begun");
        drop(next);
        assert_eq!(class(), NORMAL_PRIORITY_CLASS.0);
    }
}
