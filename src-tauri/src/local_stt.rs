//! On-device speech: Parakeet v3 through sherpa-onnx. Loading takes 6-13 s, so with "Use local
//! model" on it loads at app start and stays loaded; as a cloud fallback only it is freed after
//! a quiet spell so ~1 GB of RAM isn't held all day.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use sherpa_onnx::{OfflineRecognizer, OfflineRecognizerConfig};

use crate::local_models;

const IDLE_UNLOAD: Duration = Duration::from_secs(15 * 60);

struct Loaded {
    recognizer: OfflineRecognizer,
    last_used: Instant,
}

static ENGINE: Mutex<Option<Loaded>> = Mutex::new(None);
/// Local mode is on: never unload, the next dictation must not wait for a reload.
static PINNED: AtomicBool = AtomicBool::new(false);

const SAMPLE_RATE: usize = 16_000;
/// A take is decoded in pieces while the user talks, each cut at the quietest moment 8-14 s in
/// (a gap between words). Only the last piece is left after release, so the wait stays ~1-3 s
/// at any length, and no single decode is long enough to run the model out of memory.
const PIECE_MIN: usize = 8 * SAMPLE_RATE;
const PIECE_MAX: usize = 14 * SAMPLE_RATE;
const QUIET_WINDOW: usize = SAMPLE_RATE / 10;

/// End of the next piece starting at `from`, once a full piece of audio is in.
pub fn next_cut(pcm: &[i16], from: usize) -> Option<usize> {
    if pcm.len() < from + PIECE_MAX {
        return None;
    }
    let energy = |s: usize| pcm[s..s + QUIET_WINDOW].iter().map(|&x| (x as i64) * (x as i64)).sum::<i64>();
    let quietest = (from + PIECE_MIN..=from + PIECE_MAX - QUIET_WINDOW)
        .step_by(QUIET_WINDOW / 2)
        .min_by_key(|&s| energy(s))?;
    Some(quietest + QUIET_WINDOW / 2)
}

/// Keep the model loaded (local mode on) or let it go after idle (fallback only).
pub fn set_pinned(on: bool) {
    PINNED.store(on, Ordering::SeqCst);
    if on {
        prewarm();
    }
}

/// The DLLs are delay-loaded: load them by full path first so nothing else on the
/// search path (System32 ships its own onnxruntime.dll) is picked up.
#[cfg(windows)]
fn load_dlls(dir: &std::path::Path) -> Result<(), String> {
    use std::os::windows::ffi::OsStrExt;
    use windows::core::PCWSTR;
    use windows::Win32::System::LibraryLoader::LoadLibraryW;
    for name in ["onnxruntime.dll", "sherpa-onnx-c-api.dll"] {
        let wide: Vec<u16> = dir.join(name).as_os_str().encode_wide().chain([0]).collect();
        unsafe { LoadLibraryW(PCWSTR(wide.as_ptr())) }
            .map_err(|e| format!("Could not load {name}: {e}"))?;
    }
    Ok(())
}

fn create() -> Result<OfflineRecognizer, String> {
    create_from(&local_models::models_dir(), &local_models::ensure_engine()?)
}

fn create_from(models: &std::path::Path, engine: &std::path::Path) -> Result<OfflineRecognizer, String> {
    #[cfg(windows)]
    load_dlls(engine)?;
    #[cfg(not(windows))]
    let _ = engine;
    let path = |i: usize| Some(models.join(local_models::SPEECH[i].name).to_string_lossy().into_owned());
    let mut config = OfflineRecognizerConfig::default();
    config.model_config.transducer.encoder = path(0);
    config.model_config.transducer.decoder = path(1);
    config.model_config.transducer.joiner = path(2);
    config.model_config.tokens = path(3);
    config.model_config.model_type = Some("nemo_transducer".into());
    config.model_config.num_threads = std::thread::available_parallelism()
        .map(|n| (n.get() / 2).clamp(2, 8) as i32)
        .unwrap_or(4);
    let started = Instant::now();
    let recognizer = OfflineRecognizer::create(&config).ok_or("The on-device speech model failed to load.")?;
    log::info!("Local speech model loaded in {} ms", started.elapsed().as_millis());
    Ok(recognizer)
}

fn decode(r: &OfflineRecognizer, samples: &[f32]) -> String {
    let stream = r.create_stream();
    stream.accept_waveform(16_000, samples);
    r.decode(&stream);
    stream.get_result().map(|res| res.text.trim().to_string()).unwrap_or_default()
}

fn with_engine<T>(f: impl FnOnce(&OfflineRecognizer) -> T) -> Result<T, String> {
    let mut slot = ENGINE.lock().map_err(|_| "speech engine lock poisoned".to_string())?;
    if slot.is_none() {
        *slot = Some(Loaded { recognizer: create()?, last_used: Instant::now() });
    }
    let loaded = slot.as_mut().expect("just loaded");
    loaded.last_used = Instant::now();
    Ok(f(&loaded.recognizer))
}

/// Load in the background while the user is still talking.
pub fn prewarm() {
    std::thread::spawn(|| {
        if let Err(e) = with_engine(|_| ()) {
            log::warn!("Local speech prewarm failed: {e}");
        }
        schedule_unload();
    });
}

/// One watcher thread for the app's lifetime frees the model once it sits idle.
fn schedule_unload() {
    static WATCHER: std::sync::Once = std::sync::Once::new();
    WATCHER.call_once(|| {
        std::thread::spawn(|| loop {
            std::thread::sleep(Duration::from_secs(60));
            if let Ok(mut slot) = ENGINE.try_lock() {
                if !PINNED.load(Ordering::SeqCst) && slot.as_ref().is_some_and(|l| l.last_used.elapsed() >= IDLE_UNLOAD) {
                    *slot = None;
                    log::info!("Local speech model unloaded after idle");
                }
            }
        });
    });
}

pub fn unload() {
    if let Ok(mut slot) = ENGINE.lock() {
        *slot = None;
    }
}

/// 16 kHz mono PCM → text. Blocking; call from `spawn_blocking`.
pub fn transcribe_blocking(pcm: &[i16]) -> Result<String, String> {
    let samples: Vec<f32> = pcm.iter().map(|&s| s as f32 / 32768.0).collect();
    let started = Instant::now();
    let text = with_engine(|r| decode(r, &samples))?;
    log::info!(
        "Local speech: {:.1}s audio in {} ms ({} chars)",
        pcm.len() as f64 / 16_000.0,
        started.elapsed().as_millis(),
        text.len()
    );
    schedule_unload();
    Ok(text)
}

pub async fn transcribe(pcm: Vec<i16>) -> Result<String, String> {
    tokio::task::spawn_blocking(move || transcribe_blocking(&pcm))
        .await
        .map_err(|e| format!("Local speech task failed: {e}"))?
}

/// On-device mode for this dictation: switched on and installed, and every picked language
/// is one the local model knows.
pub fn usable(languages: &[String]) -> bool {
    local_models::installed()
        && !languages.is_empty()
        && languages.iter().all(|l| local_models::supports_language(l))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pieces_end_in_the_pause_between_words() {
        let mut pcm = vec![8_000i16; 20 * SAMPLE_RATE];
        let gap = 11 * SAMPLE_RATE;
        pcm[gap..gap + SAMPLE_RATE / 4].fill(0);
        assert_eq!(next_cut(&pcm[..13 * SAMPLE_RATE], 0), None, "waits for a full piece");
        let cut = next_cut(&pcm, 0).unwrap();
        assert!((gap..gap + SAMPLE_RATE / 4).contains(&cut), "cut {cut} outside the pause");
        assert_eq!(next_cut(&pcm, cut), None);
        // Five minutes of speech is always split into pieces no longer than PIECE_MAX.
        let long = vec![8_000i16; 300 * SAMPLE_RATE];
        let mut from = 0;
        while let Some(c) = next_cut(&long, from) {
            assert!(c - from >= PIECE_MIN && c - from <= PIECE_MAX);
            from = c;
        }
        assert!(long.len() - from < PIECE_MAX);
    }

    /// Real model, 5-minute take: the clip repeated with short pauses, decoded in pieces (what
    /// dictation does) and then whole. Same env vars as below. Prints timings; checks every
    /// repetition's words survive the piece seams.
    #[test]
    #[ignore]
    fn five_minute_take_in_pieces() {
        let models = std::path::PathBuf::from(std::env::var("MAXSPEECH_TEST_MODELS").unwrap());
        let engine = std::path::PathBuf::from(std::env::var("MAXSPEECH_TEST_ENGINE").unwrap());
        let wav = std::fs::read(std::env::var("MAXSPEECH_TEST_WAV").unwrap()).unwrap();
        let data = wav.windows(4).position(|w| w == b"data").unwrap() + 8;
        let clip: Vec<i16> = wav[data..].chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
        let mut pcm = Vec::new();
        let mut reps = 0;
        while pcm.len() < 300 * SAMPLE_RATE {
            pcm.extend_from_slice(&clip);
            pcm.extend(std::iter::repeat(0i16).take(SAMPLE_RATE * 6 / 10));
            reps += 1;
        }
        let f = |p: &[i16]| p.iter().map(|&s| s as f32 / 32768.0).collect::<Vec<f32>>();
        let r = create_from(&models, &engine).expect("load");
        let (mut from, mut text, mut slowest) = (0, String::new(), 0u128);
        let t = Instant::now();
        while let Some(cut) = next_cut(&pcm, from) {
            let p = Instant::now();
            text.push_str(&decode(&r, &f(&pcm[from..cut])));
            text.push(' ');
            slowest = slowest.max(p.elapsed().as_millis());
            from = cut;
        }
        let tail = Instant::now();
        text.push_str(&decode(&r, &f(&pcm[from..])));
        println!(
            "{:.0}s audio, {reps} reps: pieces {} ms total, slowest piece {slowest} ms, tail after release {} ms",
            pcm.len() as f64 / 16_000.0,
            t.elapsed().as_millis(),
            tail.elapsed().as_millis()
        );
        let key = decode(&r, &f(&clip)).to_lowercase();
        let word = key.split_whitespace().max_by_key(|w| w.len()).unwrap().trim_matches(|c: char| !c.is_alphanumeric()).to_string();
        let found = text.to_lowercase().matches(&word).count();
        println!("key word {word:?} found {found}/{reps}");
        let t = Instant::now();
        let whole = decode(&r, &f(&pcm));
        println!("whole 5-min decode {} ms, {} chars (pieces {} chars)", t.elapsed().as_millis(), whole.len(), text.len());
        assert!(found >= reps - 1, "words lost at piece seams: {found}/{reps}");
    }

    /// Real model run. Needs MAXSPEECH_TEST_MODELS (Parakeet files) and MAXSPEECH_TEST_ENGINE
    /// (sherpa-onnx DLLs) plus MAXSPEECH_TEST_WAV (16 kHz mono 16-bit). Never touches app data.
    #[test]
    #[ignore]
    fn parakeet_transcribes_a_real_clip() {
        let models = std::path::PathBuf::from(std::env::var("MAXSPEECH_TEST_MODELS").unwrap());
        let engine = std::path::PathBuf::from(std::env::var("MAXSPEECH_TEST_ENGINE").unwrap());
        let wav = std::fs::read(std::env::var("MAXSPEECH_TEST_WAV").unwrap()).unwrap();
        let pcm: Vec<f32> = wav[44..]
            .chunks_exact(2)
            .map(|b| i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.0)
            .collect();
        let t = Instant::now();
        let r = create_from(&models, &engine).expect("load");
        let load_ms = t.elapsed().as_millis();
        let t = Instant::now();
        let text = decode(&r, &pcm);
        println!("load {load_ms} ms, {:.1}s audio decoded in {} ms: {text}", pcm.len() as f64 / 16_000.0, t.elapsed().as_millis());
        let lower = text.to_lowercase();
        assert!(lower.contains("wednesday") && lower.contains("mobile app"), "{text}");
    }
}
