//! What the user changed after a dictation, kept as a test set for accuracy work: the words that
//! were heard, the words they made of them, and the recording. Off until they turn it on, only on
//! this computer, never uploaded, and never used to learn words.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::store::Store;

pub const SETTING: &str = "keep_corrections";
/// Newest ones kept: a recording is 2 MB a minute.
const MAX_KEPT: usize = 300;

#[derive(Debug, Serialize, Deserialize)]
pub struct Correction {
    pub heard: String,
    pub corrected: String,
    pub app: String,
    pub saved_at: String,
}

pub fn enabled(store: &Store) -> bool {
    store.get_setting(SETTING).ok().flatten().as_deref() == Some("true")
}

pub fn dir() -> PathBuf {
    PathBuf::from(crate::store::data_dir()).join("corrections")
}

/// Saving and deleting take turns, so a field still being watched cannot bring back what was
/// deleted. Never take it while holding the database.
static TURN: Mutex<()> = Mutex::new(());
/// Goes up when the user deletes all of them.
static CLEARED: AtomicUsize = AtomicUsize::new(0);

/// `recording`: copied, because only the newest 10 recordings are kept.
pub fn save(dir: &Path, id: i64, heard: &str, corrected: &str, app: &str, recording: Option<&str>) -> std::io::Result<()> {
    let _turn = TURN.lock().unwrap_or_else(|e| e.into_inner());
    write(dir, id, heard, corrected, app, recording)
}

fn write(dir: &Path, id: i64, heard: &str, corrected: &str, app: &str, recording: Option<&str>) -> std::io::Result<()> {
    if heard.trim() == corrected.trim() || corrected.trim().is_empty() {
        return Ok(());
    }
    std::fs::create_dir_all(dir)?;
    let file = dir.join(format!("{id}.json"));
    // Edited twice: still what was heard the first time.
    let first = std::fs::read(&file).ok().and_then(|b| serde_json::from_slice::<Correction>(&b).ok());
    let correction = Correction {
        heard: first.map_or_else(|| heard.trim().to_string(), |c| c.heard),
        corrected: corrected.trim().to_string(),
        app: app.to_string(),
        saved_at: chrono::Local::now().to_rfc3339(),
    };
    if let Some(wav) = recording.filter(|p| Path::new(p).is_file()) {
        std::fs::copy(wav, dir.join(format!("{id}.wav")))?;
    }
    std::fs::write(file, serde_json::to_vec_pretty(&correction)?)?;
    let mut all = ids(dir);
    all.sort_unstable();
    for old in &all[..all.len().saturating_sub(MAX_KEPT)] {
        remove(dir, *old);
    }
    Ok(())
}

pub fn ids(dir: &Path) -> Vec<i64> {
    std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| e.file_name().to_str()?.strip_suffix(".json")?.parse().ok())
        .collect()
}

pub fn delete(dir: &Path, id: i64) {
    let _turn = TURN.lock().unwrap_or_else(|e| e.into_inner());
    remove(dir, id);
}

pub fn delete_all(dir: &Path) -> std::io::Result<()> {
    let _turn = TURN.lock().unwrap_or_else(|e| e.into_inner());
    CLEARED.fetch_add(1, Ordering::SeqCst);
    if dir.exists() {
        std::fs::remove_dir_all(dir)?;
    }
    Ok(())
}

fn remove(dir: &Path, id: i64) {
    for kind in ["json", "wav"] {
        let _ = std::fs::remove_file(dir.join(format!("{id}.{kind}")));
    }
}

/// What the user made of `pasted` inside the text of their field. None if it is unchanged, gone,
/// or so different that it is new writing rather than a correction.
pub fn edited(pasted: &str, field: &str) -> Option<String> {
    let ours: Vec<&str> = pasted.split_whitespace().collect();
    let theirs: Vec<&str> = field.split_whitespace().collect();
    // Text that touches it, like the dictation before ("today.Ask"), is not an edit.
    let touched = |i: usize, other: &str| {
        (i == 0 && other.ends_with(ours[i]))
            || (i + 1 == ours.len() && !ours[i].ends_with(char::is_alphanumeric) && other.starts_with(ours[i]))
    };
    // Fewest changed words between `ours` and any stretch of `theirs`: (changes, stretch start).
    let mut row: Vec<(usize, usize)> = (0..=theirs.len()).map(|j| (0, j)).collect();
    for (i, word) in ours.iter().enumerate() {
        let mut diagonal = row[0];
        row[0] = (i + 1, 0);
        for (j, other) in theirs.iter().enumerate() {
            let above = row[j + 1];
            let swap = (diagonal.0 + usize::from(word != other && !touched(i, other)), diagonal.1);
            row[j + 1] = swap.min((above.0 + 1, above.1)).min((row[j].0 + 1, row[j].1));
            diagonal = above;
        }
    }
    let (end, &(changes, start)) = row.iter().enumerate().min_by_key(|(j, r)| (r.0, std::cmp::Reverse(*j)))?;
    if changes == 0 || changes > ours.len() * 2 / 5 {
        return None;
    }
    let mut kept = theirs[start..end].to_vec();
    for (at, i) in [(0, 0), (kept.len().checked_sub(1)?, ours.len() - 1)] {
        if touched(i, kept[at]) {
            kept[at] = ours[i];
        }
    }
    Some(kept.join(" "))
}

/// Watch the field a dictation was pasted into, until the user moves on, and keep what they
/// changed in it. `still_here`: false once they dictate again. `wanted`: false once the dictation
/// is deleted or the switch is off.
#[cfg(windows)]
pub fn watch_field(
    id: i64,
    pasted: String,
    app: String,
    recording: Option<String>,
    still_here: impl Fn() -> bool + Send + 'static,
    wanted: impl Fn() -> bool + Send + 'static,
) {
    use std::time::Duration;
    const LOOK_EVERY: Duration = Duration::from_millis(1_000);
    const LOOKS: usize = 90;
    let cleared = CLEARED.load(Ordering::SeqCst);
    std::thread::spawn(move || {
        let Some(field) = crate::field::Field::focused() else { return };
        let room = pasted.chars().count() as i32 * 2 + 200;
        let (mut last, mut settled) = (None, None);
        for _ in 0..LOOKS {
            std::thread::sleep(LOOK_EVERY);
            if !still_here() || !field.has_focus() {
                break;
            }
            let now = field.around_cursor(room, room).and_then(|t| edited(&pasted, &t));
            // Seen twice the same: not in the middle of typing.
            if now.is_some() && now == last {
                settled = now.clone();
            }
            last = now;
        }
        if let Some(corrected) = settled {
            let _turn = TURN.lock().unwrap_or_else(|e| e.into_inner());
            if CLEARED.load(Ordering::SeqCst) != cleared || !wanted() {
                return;
            }
            match write(&dir(), id, &pasted, &corrected, &app, recording.as_deref()) {
                Ok(()) => log::info!("Correction kept for dictation {id}"),
                Err(e) => log::warn!("Could not keep a correction: {e}"),
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_what_the_user_changed() {
        let pasted = "Ask Sara to send the report today.";
        assert_eq!(edited(pasted, "Hi all. Ask Sarah to send the report today. Thanks"), Some("Ask Sarah to send the report today.".into()));
        assert_eq!(edited("then call Sara", "ok then call Sarah"), Some("then call Sarah".into()));
        // The dictation before and after it, without a space between.
        assert_eq!(edited(pasted, "Hi all.Ask Sara to send the report today.Thanks"), None);
        assert_eq!(edited(pasted, "Hi all.Ask Sarah to send the report today.Thanks"), Some("Ask Sarah to send the report today.".into()));
        // Untouched, sent, too short to tell, or rewritten.
        assert_eq!(edited(pasted, "Hi all. Ask Sara to send the report today. More text"), None);
        assert_eq!(edited(pasted, ""), None);
        assert_eq!(edited("Sara", "Something else here"), None);
        assert_eq!(edited(pasted, "Ask Tom whether he could finish it by Friday."), None);
    }

    #[test]
    fn keeps_the_recording_and_the_first_words_heard() {
        let dir = std::env::temp_dir().join(format!("maxspeech-corrections-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let wav = dir.with_extension("wav");
        std::fs::write(&wav, b"RIFF").unwrap();
        save(&dir, 7, "same", "same ", "App", None).unwrap();
        assert!(ids(&dir).is_empty(), "nothing changed, nothing kept");
        save(&dir, 7, "ask sara", "ask Sarah", "App", wav.to_str()).unwrap();
        save(&dir, 7, "ask Sarah", "ask Sarah!", "App", None).unwrap();
        let kept: Correction = serde_json::from_slice(&std::fs::read(dir.join("7.json")).unwrap()).unwrap();
        assert_eq!((kept.heard.as_str(), kept.corrected.as_str()), ("ask sara", "ask Sarah!"));
        assert!(dir.join("7.wav").is_file());
        for id in 100..100 + MAX_KEPT as i64 {
            save(&dir, id, "a", "b", "App", None).unwrap();
        }
        assert_eq!(ids(&dir).len(), MAX_KEPT);
        assert!(!dir.join("7.wav").exists(), "the oldest made room, with its recording");
        delete_all(&dir).unwrap();
        assert!(ids(&dir).is_empty());
        std::fs::remove_file(&wav).unwrap();
    }

    fn words_wrong(text: &str, right: &str) -> usize {
        let (a, b): (Vec<_>, Vec<_>) = (text.split_whitespace().collect(), right.split_whitespace().collect());
        let mut row: Vec<usize> = (0..=b.len()).collect();
        for (i, word) in a.iter().enumerate() {
            let mut diagonal = std::mem::replace(&mut row[0], i + 1);
            for (j, other) in b.iter().enumerate() {
                let swap = diagonal + usize::from(word != other);
                diagonal = row[j + 1];
                row[j + 1] = swap.min(diagonal + 1).min(row[j] + 1);
            }
        }
        row[b.len()]
    }

    /// Scores today's on-device speech and dictionary on the saved corrections. Run it before and
    /// after an accuracy change:
    /// cargo test --release --bin maxspeech score_saved -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn score_saved_corrections() {
        assert_eq!(words_wrong("ask sara today", "ask Sarah to day"), 3);
        let (store, dir) = (Store::new().unwrap(), dir());
        let (mut words, mut wrong_then, mut wrong_now) = (0, 0, 0);
        for id in ids(&dir) {
            let Ok(pcm) = crate::recording::read_wav_i16(&dir.join(format!("{id}.wav"))) else { continue };
            let kept: Correction = serde_json::from_slice(&std::fs::read(dir.join(format!("{id}.json"))).unwrap()).unwrap();
            let heard = crate::local_stt::transcribe(pcm).await.unwrap();
            let now = crate::pipeline::vocab::expand_macros(&heard, &store, true, &[]);
            let (then, again) = (words_wrong(&kept.heard, &kept.corrected), words_wrong(&now, &kept.corrected));
            println!("{id}: {then} wrong then, {again} now\n  right: {}\n  now:   {now}", kept.corrected);
            words += kept.corrected.split_whitespace().count();
            wrong_then += then;
            wrong_now += again;
        }
        println!("{words} words: {wrong_then} wrong then, {wrong_now} wrong now");
    }

    /// The field in front holds "Ask Sara to send the report today." and gets edited meanwhile.
    #[cfg(windows)]
    #[test]
    #[ignore]
    fn keeps_an_edit_made_in_a_real_field() {
        let (id, dir) = (900_000_001, dir());
        delete(&dir, id);
        watch_field(id, "Ask Sara to send the report today.".into(), "Test".into(), std::env::var("MAXSPEECH_TEST_WAV").ok(), || true, || true);
        std::thread::sleep(std::time::Duration::from_secs(12));
        let kept: Correction = serde_json::from_slice(&std::fs::read(dir.join(format!("{id}.json"))).expect("kept")).unwrap();
        println!("{kept:?}");
        assert_eq!(kept.corrected, "Ask Sarah to send the report today.");
    }
}
