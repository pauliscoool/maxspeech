//! When live transcription returns nothing, retry from the recorded audio and,
//! if that fails too, keep the recording as a "failed" History entry so the
//! dictation is never silently lost.

use std::time::Duration;

use tauri::{Emitter, Manager};
use tauri_plugin_notification::NotificationExt;

use crate::i18n::t;

use crate::recording::{self, MAX_REMAKE_RECORDINGS, WAV_SAMPLE_RATE};
use crate::store::Store;
use crate::stt::batch;

const MIN_SECS: f64 = 0.8;
const WINDOW_MS: usize = 100;
/// Ambient room noise sits well under this; speech is far above it.
const VOICE_RMS: f64 = 350.0;
const MIN_VOICE_WINDOWS: usize = 3;
/// Soft-spoken speech on a low-gain mic still clears this; a silent room does not.
const QUIET_VOICE_RMS: f64 = 220.0;
const ATTEMPTS: usize = 2;
const AUTO_RETRIES: usize = 3;
const AUTO_RETRY_DELAY: Duration = Duration::from_secs(5);
const RETRY_BACKOFF: Duration = Duration::from_millis(1500);

fn rms(window: &[i16]) -> f64 {
    if window.is_empty() {
        return 0.0;
    }
    let sum: f64 = window.iter().map(|&s| (s as f64) * (s as f64)).sum();
    (sum / window.len() as f64).sqrt()
}

/// True when the recording is long enough and loud enough to have held speech,
/// so an accidental tap or a silent mic doesn't clutter History with failures.
pub fn has_speech(pcm: &[i16]) -> bool {
    (pcm.len() as f64) >= WAV_SAMPLE_RATE as f64 * MIN_SECS && has_voice(pcm)
}

/// ~300 ms at speech level, at any length: a short last word passes, a click or two doesn't.
pub fn has_voice(pcm: &[i16]) -> bool {
    pcm.chunks(WAV_SAMPLE_RATE as usize * WINDOW_MS / 1000)
        .filter(|w| rms(w) > VOICE_RMS)
        .count()
        >= MIN_VOICE_WINDOWS
}

/// Quieter, shorter bar than [has_speech]: ~200ms above a low floor. Used to
/// dismiss the overlay instantly when the user said nothing at all.
pub fn heard_voice(pcm: &[i16]) -> bool {
    let window = WAV_SAMPLE_RATE as usize * WINDOW_MS / 1000;
    if window == 0 {
        return false;
    }
    pcm.chunks(window).filter(|w| rms(w) > QUIET_VOICE_RMS).count() >= 2
}

/// [retry_transcribe] error when the audio really has no words (not a network failure).
pub const NO_SPEECH: &str = "No speech recognized";

/// Re-transcribe the session audio with the batch API. Retries network/API
/// errors once; an empty transcript is final (the audio really has no words).
pub async fn retry_transcribe(
    pcm: &[i16],
    language: &str,
    language_hints: &[String],
    keyterms: &[String],
) -> Result<String, String> {
    let path = recording::recordings_dir().join("retry_tmp.wav");
    recording::write_wav_i16(&path, pcm, WAV_SAMPLE_RATE)
        .map_err(|e| format!("Could not save the recording: {e}"))?;
    let path_str = path.to_string_lossy().into_owned();

    // Outer deadline covers the batch client's own retry: 2 requests plus backoff.
    let attempt_timeout = batch::request_timeout(pcm.len() * 2) * 2 + Duration::from_secs(5);
    let mut last = String::from(NO_SPEECH);
    for attempt in 0..ATTEMPTS {
        let call = batch::transcribe_take(&path_str, language, language_hints, keyterms);
        match tokio::time::timeout(attempt_timeout, call).await {
            Ok(Ok(result)) => {
                let text = result.text.trim().to_string();
                if text.is_empty() {
                    last = NO_SPEECH.into();
                    break;
                }
                recording::delete_recording_file(&path_str);
                return Ok(text);
            }
            Ok(Err(e)) => last = crate::i18n::t1("failed_detail", e),
            Err(_) => last = crate::i18n::t("failed_timeout"),
        }
        log::warn!("Dictation retry {} failed: {last}", attempt + 1);
        if attempt + 1 < ATTEMPTS {
            tokio::time::sleep(RETRY_BACKOFF).await;
        }
    }
    recording::delete_recording_file(&path_str);
    Err(last)
}

/// On-device mode goes straight to the local model. Otherwise cloud first, and when the cloud
/// can't be reached (offline, airplane mode) the local model takes over if it covers the language.
/// `cloud_down`: the live stream never connected, so skip the cloud retries (5-40 s of waiting
/// on a dead network) and go local at once.
pub async fn transcribe_cloud_or_local(
    pcm: &[i16],
    language: &str,
    language_hints: &[String],
    keyterms: &[String],
    local_first: bool,
    local_ok: bool,
    cloud_down: bool,
) -> Result<String, String> {
    if local_ok && cloud_down && !local_first {
        log::warn!("Cloud unreachable during the take; using the on-device model");
    } else if !local_first {
        match retry_transcribe(pcm, language, language_hints, keyterms).await {
            Err(e) if local_ok && e != NO_SPEECH => log::warn!("Cloud transcription failed ({e}); using the on-device model"),
            other => return other,
        }
    }
    let text = crate::local_stt::transcribe(pcm.to_vec()).await?;
    if text.is_empty() {
        Err(NO_SPEECH.into())
    } else {
        Ok(text)
    }
}

/// Save the audio as a failed History entry (shows at the top with a Retry button).
pub fn save_failed(
    app: &tauri::AppHandle,
    app_name: &str,
    reason: &str,
    pcm: &[i16],
) -> Option<i64> {
    let store = app.try_state::<Store>()?;
    let hid = match store.add_failed_history(reason, app_name) {
        Ok(id) => id,
        Err(e) => {
            log::error!("Could not record failed dictation: {e}");
            return None;
        }
    };
    let path = recording::wav_path_for_history_id(hid);
    match recording::write_wav_i16(&path, pcm, WAV_SAMPLE_RATE) {
        Ok(()) => {
            let _ = store.set_history_recording_path(hid, Some(&path.to_string_lossy()));
            if let Err(e) = store.prune_recordings(MAX_REMAKE_RECORDINGS) {
                log::warn!("prune_recordings: {e}");
            }
        }
        Err(e) => log::warn!("Failed to save recording for failed dictation: {e}"),
    }
    let _ = app.emit(
        "history-failed",
        serde_json::json!({ "id": hid, "text": reason, "app_name": app_name }),
    );
    Some(hid)
}

/// Native toast so a failure is visible even when the overlay pill is gone.
/// `title_key` is a line in src/locales; `body` is finished text.
pub fn notify(app: &tauri::AppHandle, title_key: &str, body: &str) {
    if let Err(e) = app.notification().builder().title(t(title_key)).body(body).show() {
        log::warn!("Could not show notification: {e}");
    }
}

/// Re-run a failed dictation from its saved recording every few seconds, telling the
/// user how each attempt went. Gives up after [`AUTO_RETRIES`] and leaves it in History.
pub fn spawn_auto_retry(app: tauri::AppHandle, history_id: i64, target_exe: Option<String>) {
    // If the user dictates again before this lands, copy instead of pasting mid-session.
    let epoch = super::current_paste_epoch(&app);
    tauri::async_runtime::spawn(async move {
        for attempt in 1..=AUTO_RETRIES {
            tokio::time::sleep(AUTO_RETRY_DELAY).await;
            let auto = target_exe.as_deref().map(|exe| (exe, epoch));
            match crate::remake_core(&app, history_id, auto, false).await {
                Ok((_, pasted)) => {
                    let body = if pasted { "note_recovered_pasted" } else { "note_recovered_copied" };
                    notify(&app, "note_recovered", &t(body));
                    let _ = app.emit("history-updated", history_id);
                    return;
                }
                Err(e) => {
                    log::warn!("Auto-retry {attempt}/{AUTO_RETRIES} failed: {e}");
                    if attempt < AUTO_RETRIES {
                        notify(&app, "note_again", &t("note_again_body"));
                    }
                }
            }
        }
        notify(&app, "note_failed", &t("note_gave_up_body"));
    });
}

/// The partial live text is already pasted; fetch the full transcript in the
/// background and copy it, since pasting again would duplicate the partial text.
pub fn spawn_full_recovery(app: tauri::AppHandle, history_id: i64) {
    tauri::async_runtime::spawn(async move {
        for attempt in 1..=AUTO_RETRIES {
            tokio::time::sleep(AUTO_RETRY_DELAY).await;
            match crate::remake_core(&app, history_id, None, true).await {
                Ok(_) => {
                    notify(&app, "note_full", &t("note_full_body"));
                    let _ = app.emit("history-updated", history_id);
                    return;
                }
                Err(e) => log::warn!("Full-transcript recovery {attempt}/{AUTO_RETRIES} failed: {e}"),
            }
        }
        notify(&app, "note_part", &t("note_part_body"));
    });
}

#[cfg(test)]
mod tests {
    use super::{has_speech, has_voice, retry_transcribe};

    /// Live check: re-transcribe one of the user's saved recordings.
    /// cargo test retry_live -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn retry_live_from_saved_recording() {
        let wav = std::fs::read_dir(crate::recording::recordings_dir())
            .expect("no recordings dir")
            .filter_map(|e| e.ok())
            .map(|e| e.path())
            .find(|p| p.extension().is_some_and(|x| x == "wav") && !p.ends_with("retry_tmp.wav"))
            .expect("no saved recording to test with");
        let bytes = std::fs::read(&wav).unwrap();
        let pcm: Vec<i16> = bytes[44..]
            .chunks_exact(2)
            .map(|b| i16::from_le_bytes([b[0], b[1]]))
            .collect();
        assert!(has_speech(&pcm), "saved recording should count as speech");
        let text = retry_transcribe(&pcm, "en", &[], &[]).await.expect("retry failed");
        println!("RECOVERED {} chars: {}", text.len(), text.chars().take(120).collect::<String>());
        assert!(!text.is_empty());
    }

    /// Live check: every WAV in MAXSPEECH_TAKES as if English and Russian were both picked.
    /// cargo test take_live -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn take_live_with_two_languages() {
        let hints = ["en".to_string(), "ru".to_string()];
        let terms = crate::stt::deepgram::merge_keyterms(vec![]);
        for entry in std::fs::read_dir(std::env::var("MAXSPEECH_TAKES").expect("MAXSPEECH_TAKES")).unwrap() {
            let path = entry.unwrap().path();
            let p = path.to_string_lossy();
            let old = crate::stt::batch::transcribe_with_language_and_keyterms(&p, "multi", &hints, &terms).await.unwrap();
            let t = std::time::Instant::now();
            let new = crate::stt::batch::transcribe_take(&p, "multi", &hints, &terms).await.unwrap();
            println!("{} {} ms\n  mixed: {}\n  now:   {}", path.file_name().unwrap().to_string_lossy(), t.elapsed().as_millis(), old.text, new.text);
            assert!(!new.text.is_empty());
        }
    }

    #[test]
    fn silence_and_taps_are_not_speech() {
        assert!(!has_speech(&[]));
        assert!(!has_speech(&vec![0i16; 16_000]));
        assert!(!has_speech(&vec![3000i16; 4_000])); // loud but only 0.25s
        assert!(has_voice(&vec![3000i16; 6_400]), "a 0.4 s word");
        let mut clicks = vec![0i16; 16_000];
        clicks[..3_200].fill(3000);
        assert!(!has_voice(&clicks), "two 100 ms blips");
    }

    #[test]
    fn sustained_loud_audio_is_speech() {
        let pcm: Vec<i16> = (0..24_000)
            .map(|i| ((i as f64 * 0.3).sin() * 4000.0) as i16)
            .collect();
        assert!(has_speech(&pcm));
    }
}
