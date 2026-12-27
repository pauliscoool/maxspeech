use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{Device, SampleFormat, SupportedStreamConfig};
use serde::Serialize;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};
use tauri::Emitter;

use crate::leveler::Leveler;

const TARGET_RATE: u32 = 16000;
/// 50 ms at 16 kHz: a snappy start and end.
const CHUNK: usize = TARGET_RATE as usize / 20;
const BAR_COUNT: usize = 20;

// Visual meter — tuned so quiet PC / USB mics still drive a lively swell
// (laptop built-ins are louder; metering the leveled signal equalizes them).
const NOISE_GATE: f32 = 0.00035;
const LEVEL_GAIN: f32 = 12.0;

/// Empty / "default" means follow the OS default input device.
pub const MIC_DEVICE_DEFAULT: &str = "default";

static FRAME: AtomicU64 = AtomicU64::new(0);
/// Loudest raw sample this take, as f32 bits. Near zero = muted/dead mic.
static RAW_PEAK_BITS: AtomicU32 = AtomicU32::new(0);
/// Bumped on every start/stop so a stale silent-mic check can tell its take is over.
static TAKE: AtomicU64 = AtomicU64::new(0);
/// About -66 dBFS: a muted or disconnected input; any real room noise is far louder.
const SILENT_MIC_PEAK: f32 = 0.0005;
const SILENT_MIC_CHECK_MS: u64 = 2_500;

/// Under a third of a 16-bit step: the driver is sending zeros, not sound.
const DIGITAL_SILENCE: f32 = 1e-5;
/// Opening a mic takes 0.5-1 s, and some laptop mics (Intel SST) swallow the first 500 ms after
/// it, so the first words were lost. On Windows the mic is opened ahead and between takes stays
/// open but stopped: it is off, records nothing, and a key press hears sound within ~50 ms.
/// Headsets in call mode run below this, and holding one open could keep music in call quality.
const KEEP_OPEN_MIN_RATE: u32 = 44_100;
/// A kept mic that says nothing for this long is gone (unplugged, PC slept): open it afresh. A
/// busy PC needs more than 300 ms to wake it, and opening one takes longer than this.
const REUSE_WAIT: Duration = Duration::from_millis(700);

/// Ms since `VOICE_EPOCH` (+1, so 0 = never) of the last sound of someone talking.
static LAST_VOICE_MS: AtomicU64 = AtomicU64::new(0);
/// Throttle overlay meter emits (~30 Hz) so WASAPI callbacks don't flood the WebView.
static LAST_LEVEL_EMIT_MS: AtomicU64 = AtomicU64::new(0);
const LEVEL_EMIT_MIN_MS: u64 = 33;
static VOICE_EPOCH: OnceLock<Instant> = OnceLock::new();

fn voice_clock_ms() -> u64 {
    VOICE_EPOCH.get_or_init(Instant::now).elapsed().as_millis() as u64 + 1
}

/// True once the mic has been quiet for `ms` (or no speech was heard this take).
/// Lets the hotkey-release trail end as soon as the speaker has actually stopped.
///
/// The keys that end a take are as loud as a voice but over in 10-40 ms; they don't count.
pub fn silent_for(ms: u64) -> bool {
    let last = LAST_VOICE_MS.load(Ordering::Relaxed);
    last == 0 || voice_clock_ms().saturating_sub(last) >= ms
}

#[derive(Debug, Clone, Serialize)]
pub struct MicDeviceInfo {
    pub name: String,
    pub is_default: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct MicTestResult {
    pub name: String,
    pub peak: f32,
    pub ok: bool,
    pub message: String,
}

/// What one dictation collects. The mic stream can outlive it.
struct Take {
    resampler: Option<Resampler>,
    /// The take before leveling, sample for sample.
    raw: Arc<Mutex<Vec<i16>>>,
    leveler: Leveler,
    pending: Vec<i16>,
    sender: tokio::sync::mpsc::UnboundedSender<Vec<i16>>,
    app: tauri::AppHandle,
    /// Real sound has arrived, not the zeros of a driver still waking up.
    live: bool,
    talk: Talk,
}

/// Tells talking from the click of a key: a voice stays loud for `TALK_MS`, a click does not.
/// Once someone talks, the soft end of the phrase counts too.
#[derive(Default)]
struct Talk {
    loud_ms: usize,
    talking: bool,
}

const TALK_MS: usize = 60;
const TALK_BELOW_VOICE_DB: f32 = 15.0;

impl Talk {
    /// `voiced` and `voice_db` are the leveler's view of the same 16 kHz audio.
    fn hear(&mut self, pcm: &[i16], voiced: bool, voice_db: f32) -> bool {
        const FRAME: usize = TARGET_RATE as usize / 100;
        for frame in pcm.chunks(FRAME) {
            let power = frame.iter().map(|&s| (s as f32 / 32768.0).powi(2)).sum::<f32>() / frame.len() as f32;
            if 10.0 * power.max(1e-12).log10() > voice_db - TALK_BELOW_VOICE_DB {
                self.loud_ms += frame.len() * 1000 / TARGET_RATE as usize;
            } else {
                self.loud_ms = 0;
            }
            self.talking |= voiced && self.loud_ms >= TALK_MS;
        }
        self.talking &= voiced;
        self.talking
    }
}

struct Mic {
    stream: cpal::Stream,
    label: String,
    rate: u32,
    /// The dictation being recorded; audio that arrives without one is dropped.
    take: Arc<Mutex<Option<Take>>>,
    failed: Arc<AtomicBool>,
}

impl Mic {
    fn open(device: &Device, label: String) -> Result<Self, Box<dyn std::error::Error>> {
        let supported = pick_input_config(device)?;
        let rate = supported.sample_rate().0;
        let channels = supported.channels();
        let sample_format = supported.sample_format();
        #[allow(unused_mut)]
        let mut config: cpal::StreamConfig = supported.into();
        #[cfg(windows)]
        {
            // The default is the smallest buffer Windows allows: with the on-device model filling
            // the CPU, whole seconds of a long take were overwritten before they were read.
            // Audio still arrives every ~10 ms; 2 s only adds room for a late read.
            config.buffer_size = cpal::BufferSize::Fixed(rate * 2);
        }
        log::info!("Audio: {label:?} @ {rate}Hz {channels}ch {sample_format:?}");

        let take = Arc::new(Mutex::new(None));
        let failed = Arc::new(AtomicBool::new(false));
        let stream = match sample_format {
            SampleFormat::F32 => open_stream(device, &config, &take, &failed, |s: f32| s),
            SampleFormat::I16 => open_stream(device, &config, &take, &failed, |s: i16| s as f32 / 32768.0),
            SampleFormat::U16 => open_stream(device, &config, &take, &failed, |s: u16| s as f32 / 32768.0 - 1.0),
            SampleFormat::I32 => open_stream(device, &config, &take, &failed, |s: i32| s as f32 / 2147483648.0),
            other => return Err(format!("Unsupported sample format: {other:?}").into()),
        }?;
        Ok(Self { stream, label, rate, take, failed })
    }

    fn may_stay_open(rate: u32) -> bool {
        cfg!(windows) && rate >= KEEP_OPEN_MIN_RATE
    }
}

pub struct AudioCapture {
    mic: Option<Mic>,
    /// The room's noise in the last take, so the next one can open mid-word.
    room_db: Option<f32>,
}

unsafe impl Send for AudioCapture {}
unsafe impl Sync for AudioCapture {}

impl AudioCapture {
    pub fn new() -> Self {
        Self { mic: None, room_db: None }
    }

    /// Open the chosen mic without starting it, ready for the next key press. `afresh` replaces
    /// one that may have died unnoticed. Never touches a take in progress.
    pub fn prepare(&mut self, preferred_device: Option<&str>, afresh: bool) {
        if self.mic.as_ref().is_some_and(|m| m.take.lock().unwrap().is_some()) {
            return;
        }
        let Ok((device, label)) = resolve_input_device(preferred_device) else { return };
        let ready = |m: &Mic| !afresh && m.label == label && !m.failed.load(Ordering::SeqCst);
        if self.mic.as_ref().is_some_and(ready) {
            return;
        }
        self.mic = None;
        if !pick_input_config(&device).is_ok_and(|c| Mic::may_stay_open(c.sample_rate().0)) {
            return;
        }
        match Mic::open(&device, label) {
            Ok(mic) => self.mic = Some(mic),
            Err(e) => log::warn!("Audio: could not prepare the mic: {e}"),
        }
    }

    pub fn start(
        &mut self,
        sender: tokio::sync::mpsc::UnboundedSender<Vec<i16>>,
        raw: Arc<Mutex<Vec<i16>>>,
        app: tauri::AppHandle,
        preferred_device: Option<&str>,
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (device, label) = resolve_input_device(preferred_device)?;
        FRAME.store(0, Ordering::Relaxed);
        LAST_VOICE_MS.store(0, Ordering::Relaxed);
        RAW_PEAK_BITS.store(0, Ordering::Relaxed);
        let take = TAKE.fetch_add(1, Ordering::SeqCst) + 1;
        {
            // Wrong or muted mic used to end as a silent "nothing happened"; say why instead.
            let app = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(SILENT_MIC_CHECK_MS));
                if TAKE.load(Ordering::SeqCst) != take {
                    return;
                }
                let peak = f32::from_bits(RAW_PEAK_BITS.load(Ordering::Relaxed));
                if peak < SILENT_MIC_PEAK {
                    log::warn!("Silent mic: raw peak {peak:.6} after {SILENT_MIC_CHECK_MS}ms");
                    crate::pipeline::recovery::notify(
                        &app,
                        "note_mic",
                        &crate::i18n::t("note_mic_body"),
                    );
                }
            });
        }

        let room_db = self.room_db;
        let new_take = |rate: u32| {
            let ratio = rate as f64 / TARGET_RATE as f64;
            Take {
                resampler: ((ratio - 1.0).abs() >= 0.001).then(|| Resampler::new(ratio)),
                raw: raw.clone(),
                leveler: Leveler::in_room(room_db),
                pending: Vec::with_capacity(CHUNK),
                sender: sender.clone(),
                app: app.clone(),
                live: false,
                talk: Talk::default(),
            }
        };

        if let Some(mic) = self.mic.take().filter(|m| m.label == label && !m.failed.load(Ordering::SeqCst)) {
            *mic.take.lock().unwrap() = Some(new_take(mic.rate));
            let playing = mic.stream.play().is_ok();
            let asked = Instant::now();
            while playing && FRAME.load(Ordering::Relaxed) == 0 && !mic.failed.load(Ordering::SeqCst) && asked.elapsed() < REUSE_WAIT {
                std::thread::sleep(Duration::from_millis(5));
            }
            if FRAME.load(Ordering::Relaxed) > 0 {
                log::info!("Audio: {label:?} @ {}Hz, already open", mic.rate);
                self.mic = Some(mic);
                return Ok(());
            }
            log::warn!("Audio: {label:?} no longer answers, opening it again");
            // It may have woken up just now: nothing of it may mix with the new one.
            if let Some(late) = mic.take.lock().unwrap().take() {
                late.finish();
            }
            FRAME.store(0, Ordering::Relaxed);
        }

        let mic = Mic::open(&device, label)?;
        *mic.take.lock().unwrap() = Some(new_take(mic.rate));
        mic.stream.play()?;
        self.mic = Some(mic);
        Ok(())
    }

    pub fn stop(&mut self) {
        let Some(mic) = self.mic.take() else { return };
        if mic.take.lock().unwrap().is_none() {
            // Already stopped, waiting for the next take.
            self.mic = Some(mic);
            return;
        }
        TAKE.fetch_add(1, Ordering::SeqCst);
        // Stop the callback first, then flush any leftover < CHUNK samples
        // so the last ~50ms of speech still reaches Deepgram.
        let slot = mic.take.clone();
        if Mic::may_stay_open(mic.rate) && !mic.failed.load(Ordering::SeqCst) && mic.stream.pause().is_ok() {
            self.mic = Some(mic);
        } else {
            drop(mic);
        }
        let Some(take) = slot.lock().unwrap().take() else { return };
        self.room_db = take.leveler.room_db().or(self.room_db);
        log::info!("Voice level: {:.0} dB at the mic, room {:.0} dB", take.leveler.speech_db(), take.leveler.noise_db());
        take.finish();
    }
}

fn open_stream<T: cpal::SizedSample + 'static>(
    device: &Device,
    config: &cpal::StreamConfig,
    slot: &Arc<Mutex<Option<Take>>>,
    failed: &Arc<AtomicBool>,
    to_f32: fn(T) -> f32,
) -> Result<cpal::Stream, cpal::BuildStreamError> {
    let (channels, slot, failed) = (config.channels, slot.clone(), failed.clone());
    device.build_input_stream(
        config,
        move |data: &[T], _: &cpal::InputCallbackInfo| {
            if let Some(take) = slot.lock().unwrap().as_mut() {
                take.hear(&data.iter().map(|&s| to_f32(s)).collect::<Vec<f32>>(), channels);
            }
        },
        move |err| {
            log::error!("Audio stream error: {err}");
            failed.store(true, Ordering::SeqCst);
        },
        None,
    )
}

pub fn list_microphones() -> Result<Vec<MicDeviceInfo>, Box<dyn std::error::Error>> {
    let host = cpal::default_host();
    let default_name = host
        .default_input_device()
        .and_then(|d| d.name().ok());

    let mut out = Vec::new();
    for device in host.input_devices()? {
        let Ok(name) = device.name() else { continue };
        // Skip devices that cannot open an input config at all.
        if device.default_input_config().is_err() {
            continue;
        }
        let is_default = default_name
            .as_ref()
            .is_some_and(|d| names_match(d, &name));
        out.push(MicDeviceInfo { name, is_default });
    }
    // Stable order: default first, then alphabetical.
    out.sort_by(|a, b| match (a.is_default, b.is_default) {
        (true, false) => std::cmp::Ordering::Less,
        (false, true) => std::cmp::Ordering::Greater,
        _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
    });
    Ok(out)
}

fn normalize_mic_pref(preferred: Option<&str>) -> Option<String> {
    preferred
        .map(str::trim)
        .filter(|s| !s.is_empty() && !s.eq_ignore_ascii_case(MIC_DEVICE_DEFAULT))
        .map(|s| s.to_string())
}

/// Collapse trademark glyphs / whitespace so "Intel® SST" matches across IPC/cloud.
fn normalize_device_name(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut prev_space = false;
    for ch in s.chars() {
        let c = match ch {
            '®' | '™' | '©' => ' ',
            _ => ch.to_ascii_lowercase(),
        };
        if c.is_whitespace() {
            if !prev_space && !out.is_empty() {
                out.push(' ');
                prev_space = true;
            }
            continue;
        }
        prev_space = false;
        out.push(c);
    }
    out.trim().to_string()
}

fn names_match(a: &str, b: &str) -> bool {
    a == b || normalize_device_name(a) == normalize_device_name(b)
}

/// Resolve a saved preference to a currently attached device name (exact or fuzzy).
pub fn resolve_saved_mic_name(preferred: &str, devices: &[MicDeviceInfo]) -> Option<String> {
    let pref = preferred.trim();
    if pref.is_empty() || pref.eq_ignore_ascii_case(MIC_DEVICE_DEFAULT) {
        return Some(MIC_DEVICE_DEFAULT.to_string());
    }
    devices
        .iter()
        .find(|d| names_match(&d.name, pref))
        .map(|d| d.name.clone())
}

fn resolve_input_device(
    preferred: Option<&str>,
) -> Result<(Device, String), Box<dyn std::error::Error>> {
    let host = cpal::default_host();
    let pref = normalize_mic_pref(preferred);

    if let Some(want) = pref.as_deref() {
        let mut fuzzy: Option<(Device, String)> = None;
        for device in host.input_devices()? {
            if let Ok(name) = device.name() {
                if name == want {
                    return Ok((device, name));
                }
                if fuzzy.is_none() && names_match(&name, want) {
                    fuzzy = Some((device, name));
                }
            }
        }
        if let Some(hit) = fuzzy {
            log::info!("Microphone fuzzy-matched {want:?} → {:?}", hit.1);
            return Ok(hit);
        }
        log::warn!("Saved microphone {want:?} not found — falling back to system default");
    }

    let device = host
        .default_input_device()
        .ok_or_else(|| crate::i18n::t("mic_none"))?;
    let label = device
        .name()
        .unwrap_or_else(|_| "System default".into());
    Ok((device, label))
}

/// Prefer the device's native shared-mode config (WASAPI often only supports one rate).
fn pick_input_config(device: &Device) -> Result<SupportedStreamConfig, Box<dyn std::error::Error>> {
    if let Ok(default) = device.default_input_config() {
        return Ok(default);
    }
    // Fallback: first supported config at its max rate.
    let mut ranges = device.supported_input_configs()?;
    let range = ranges
        .next()
        .ok_or("No supported input configs for microphone")?;
    Ok(range.with_max_sample_rate())
}

impl Take {
    /// Send what the leveler still holds, so the leveled audio ends where the untouched one does.
    fn finish(mut self) {
        self.pending.extend(self.leveler.flush());
        if !self.pending.is_empty() {
            let _ = self.sender.send(self.pending);
        }
    }

    fn hear(&mut self, data: &[f32], channels: u16) {
        let mono = to_mono(data, channels);
        if mono.is_empty() {
            return;
        }
        let raw_peak = mono.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        if raw_peak > f32::from_bits(RAW_PEAK_BITS.load(Ordering::Relaxed)) {
            RAW_PEAK_BITS.store(raw_peak.to_bits(), Ordering::Relaxed);
        }
        if !self.live && raw_peak > DIGITAL_SILENCE {
            self.live = true;
            log::info!("Start timing: first sound {} ms after start", crate::pipeline::since_start_ms(&self.app));
        }

        let resampled: Vec<i16> = match &mut self.resampler {
            Some(r) => r.process(&mono),
            None => mono.iter().map(|&s| (s.clamp(-1.0, 1.0) * 32767.0) as i16).collect(),
        };
        self.raw.lock().unwrap().extend_from_slice(&resampled);
        let leveled = self.leveler.process(&resampled);
        if self.talk.hear(&resampled, self.leveler.voiced(), self.leveler.speech_db()) {
            LAST_VOICE_MS.store(voice_clock_ms(), Ordering::Relaxed);
        }

        let frame = FRAME.fetch_add(1, Ordering::Relaxed);
        if frame == 0 {
            // cpal tries this too but passes a thread id where Windows wants a handle, so it never took.
            #[cfg(windows)]
            unsafe {
                use windows::Win32::System::Threading::{GetCurrentThread, SetThreadPriority, THREAD_PRIORITY_TIME_CRITICAL};
                if let Err(e) = SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_TIME_CRITICAL) {
                    log::warn!("Mic thread priority: {e}");
                }
            }
            log::info!("Start timing: first audio {} ms after start", crate::pipeline::since_start_ms(&self.app));
        }
        let now_ms = voice_clock_ms();
        let last_emit = LAST_LEVEL_EMIT_MS.load(Ordering::Relaxed);
        // The pill says "listening" on the first of these: not while the mic is still waking up.
        if self.live
            && !leveled.is_empty()
            && now_ms.saturating_sub(last_emit) >= LEVEL_EMIT_MIN_MS
            && LAST_LEVEL_EMIT_MS
                .compare_exchange(last_emit, now_ms, Ordering::Relaxed, Ordering::Relaxed)
                .is_ok()
        {
            // Flat between phrases: room noise must not look like "hearing you".
            let in_phrase = self.leveler.in_phrase();
            let heard: Vec<f32> = leveled.iter().map(|&s| if in_phrase { s as f32 / 32768.0 } else { 0.0 }).collect();
            let _ = self.app.emit("audio-level", compute_bars(&heard, BAR_COUNT, frame));
        }

        self.pending.extend_from_slice(&leveled);
        while self.pending.len() >= CHUNK {
            let _ = self.sender.send(self.pending.drain(..CHUNK).collect());
        }
    }
}

/// Downmix to mono.
/// - Stereo headsets: pick the louder channel (avg washes speech with a dead side).
/// - Mic arrays (3+ ch): average — loudest-channel often picks noise on Intel SST arrays.
fn to_mono(data: &[f32], channels: u16) -> Vec<f32> {
    let ch = channels.max(1) as usize;
    if ch == 1 {
        return data.to_vec();
    }
    let frames = data.len() / ch;
    if frames == 0 {
        return Vec::new();
    }

    if ch >= 3 {
        return (0..frames)
            .map(|frame| {
                let mut sum = 0.0f32;
                for c in 0..ch {
                    sum += data[frame * ch + c];
                }
                sum / ch as f32
            })
            .collect();
    }

    let mut energies = vec![0.0f32; ch];
    for frame in 0..frames {
        for c in 0..ch {
            let s = data[frame * ch + c];
            energies[c] += s * s;
        }
    }
    let best = energies
        .iter()
        .enumerate()
        .max_by(|a, b| a.1.partial_cmp(b.1).unwrap_or(std::cmp::Ordering::Equal))
        .map(|(i, _)| i)
        .unwrap_or(0);

    (0..frames).map(|frame| data[frame * ch + best]).collect()
}

const RESAMPLE_ZERO_CROSSINGS: f64 = 14.0;
/// Fraction of the lower Nyquist kept flat; the rest is the filter's transition band.
const RESAMPLE_CUTOFF: f64 = 0.95;
const RESAMPLE_OVERSAMPLE: usize = 64;

/// Streaming windowed-sinc resampler to `TARGET_RATE`. Linear interpolation folds
/// everything above 8 kHz (fan noise, sibilant harmonics) back into the speech
/// band; low-passing at the kernel stage removes it before decimation.
struct Resampler {
    ratio: f64,
    half: usize,
    kernel: Vec<f32>,
    buf: Vec<f32>,
    pos: f64,
}

impl Resampler {
    fn new(ratio: f64) -> Self {
        let g = RESAMPLE_CUTOFF * ratio.recip().min(1.0);
        let half = (RESAMPLE_ZERO_CROSSINGS / g).ceil() as usize;
        let steps = half * RESAMPLE_OVERSAMPLE;
        let kernel = (0..=steps + 1)
            .map(|i| {
                let x = i as f64 / RESAMPLE_OVERSAMPLE as f64;
                let z = std::f64::consts::PI * g * x;
                let sinc = if z.abs() < 1e-9 { 1.0 } else { z.sin() / z };
                let t = (x / half as f64).min(1.0);
                let w = 0.35875
                    + 0.48829 * (std::f64::consts::PI * t).cos()
                    + 0.14128 * (2.0 * std::f64::consts::PI * t).cos()
                    + 0.01168 * (3.0 * std::f64::consts::PI * t).cos();
                (g * sinc * w) as f32
            })
            .collect();
        Self {
            ratio,
            half,
            kernel,
            // Leading zeros stand in for the signal before the first sample.
            buf: vec![0.0; half],
            pos: half as f64,
        }
    }

    fn process(&mut self, input: &[f32]) -> Vec<i16> {
        self.buf.extend_from_slice(input);
        let half = self.half as f64;
        let len = self.buf.len() as f64;
        let os = RESAMPLE_OVERSAMPLE;
        let mut out = Vec::with_capacity((input.len() as f64 / self.ratio) as usize + 2);
        while self.pos + half < len {
            // The sub-sample phase is the same for every tap on one side of
            // the output point, so the kernel interpolation weight is hoisted.
            let i0 = self.pos.floor();
            let pf = self.pos - i0;
            let i0 = i0 as usize;
            let mut acc = 0.0f32;

            let a = pf * os as f64;
            let (ai, af) = (a as usize, (a - a.floor()) as f32);
            for k in 0..=(half - pf).floor() as usize {
                let i = ai + k * os;
                acc += self.buf[i0 - k] * (self.kernel[i] + (self.kernel[i + 1] - self.kernel[i]) * af);
            }
            let b = (1.0 - pf) * os as f64;
            let (bi, bf) = (b as usize, (b - b.floor()) as f32);
            for k in 0..=(half - 1.0 + pf).floor() as usize {
                let i = bi + k * os;
                acc += self.buf[i0 + 1 + k] * (self.kernel[i] + (self.kernel[i + 1] - self.kernel[i]) * bf);
            }

            out.push((acc.clamp(-1.0, 1.0) * 32767.0).round() as i16);
            self.pos += self.ratio;
        }
        let drop = (self.pos - half).floor().max(0.0) as usize;
        self.buf.drain(..drop);
        self.pos -= drop as f64;
        out
    }
}

fn compute_bars(samples: &[f32], n: usize, frame: u64) -> Vec<f32> {
    if samples.is_empty() {
        return vec![0.08; n];
    }

    let overall_rms =
        (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt();
    let peak = samples
        .iter()
        .copied()
        .map(f32::abs)
        .fold(0.0f32, f32::max);
    let energy = (overall_rms * 0.65 + peak * 0.35).max(0.0);

    let t = frame as f32 * 0.18;
    let mut bars = Vec::with_capacity(n);

    if energy < NOISE_GATE {
        // Flat idle — do not fabricate a jumping "hearing you" breathe from
        // silence. Overlay connecting vs live
        // depends on real levels from this session.
        return vec![0.08; n];
    }

    // One global loudness for the whole chunk — no per-slice chaos. A gentle
    // symmetrical wave shaped by that level; peaks read as a smooth swell.
    // Softer curve (0.58) so quiet devices jump earlier without clipping loud ones.
    let level = ((energy - NOISE_GATE * 0.35).max(0.0) * LEVEL_GAIN)
        .powf(0.58)
        .clamp(0.12, 0.98);
    for i in 0..n {
        // Bell envelope: tallest in the middle, tapering to the capsule ends.
        let center_dist = (i as f32 - (n as f32 - 1.0) / 2.0) / ((n as f32 - 1.0) / 2.0);
        let bell = 1.0 - center_dist * center_dist * 0.40;
        // Slow wave so neighboring bars differ slightly — calm, not jittery.
        let wave = 0.82 + 0.18 * ((t * 1.6 + i as f32 * 0.5).sin() * 0.5 + 0.5);
        bars.push((level * bell * wave).clamp(0.12, 0.98));
    }
    bars
}

pub fn test_microphone(
    preferred_device: Option<&str>,
    app: Option<&tauri::AppHandle>,
) -> Result<MicTestResult, Box<dyn std::error::Error>> {
    let (device, label) = resolve_input_device(preferred_device)?;
    let supported = pick_input_config(&device)?;
    let channels = supported.channels();
    let sample_format = supported.sample_format();
    let config: cpal::StreamConfig = supported.into();

    let peak = Arc::new(Mutex::new(0.0f32));
    let peak_cb = peak.clone();
    let app_cb = app.cloned();

    let err_fn = |err| log::error!("Mic test error: {err}");

    let stream = match sample_format {
        SampleFormat::F32 => device.build_input_stream(
            &config,
            move |data: &[f32], _: &cpal::InputCallbackInfo| {
                mic_test_callback(data, channels, &peak_cb, app_cb.as_ref());
            },
            err_fn,
            None,
        )?,
        SampleFormat::I16 => device.build_input_stream(
            &config,
            move |data: &[i16], _: &cpal::InputCallbackInfo| {
                let f: Vec<f32> = data.iter().map(|&s| s as f32 / 32768.0).collect();
                mic_test_callback(&f, channels, &peak_cb, app_cb.as_ref());
            },
            err_fn,
            None,
        )?,
        SampleFormat::U16 => device.build_input_stream(
            &config,
            move |data: &[u16], _: &cpal::InputCallbackInfo| {
                let f: Vec<f32> = data
                    .iter()
                    .map(|&s| (s as f32 / 32768.0) - 1.0)
                    .collect();
                mic_test_callback(&f, channels, &peak_cb, app_cb.as_ref());
            },
            err_fn,
            None,
        )?,
        SampleFormat::I32 => device.build_input_stream(
            &config,
            move |data: &[i32], _: &cpal::InputCallbackInfo| {
                let f: Vec<f32> = data
                    .iter()
                    .map(|&s| s as f32 / 2147483648.0)
                    .collect();
                mic_test_callback(&f, channels, &peak_cb, app_cb.as_ref());
            },
            err_fn,
            None,
        )?,
        other => {
            return Err(format!("Unsupported sample format for mic test: {other:?}").into());
        }
    };

    stream.play()?;
    // Longer window — Bluetooth headsets often need a moment to wake the mic path.
    std::thread::sleep(std::time::Duration::from_millis(1200));
    drop(stream);

    let peak_v = *peak.lock().unwrap();
    let ok = peak_v > 0.002;
    let message = crate::i18n::t1(if ok { "mic_hearing" } else { "mic_silent" }, &label);
    Ok(MicTestResult {
        name: label,
        peak: peak_v,
        ok,
        message,
    })
}

fn mic_test_callback(
    data: &[f32],
    channels: u16,
    peak: &Arc<Mutex<f32>>,
    app: Option<&tauri::AppHandle>,
) {
    let mono = to_mono(data, channels);
    let level = mono
        .iter()
        .map(|s| s.abs())
        .fold(0.0f32, f32::max);
    {
        let mut p = peak.lock().unwrap();
        if level > *p {
            *p = level;
        }
    }
    if let Some(app) = app {
        let meter = (level * 8.0).clamp(0.0, 1.0);
        let _ = app.emit("mic-test-level", meter);
    }
}

#[cfg(test)]
mod meter_tests {
    use super::*;

    fn tone(n: usize, amp: f32) -> Vec<f32> {
        (0..n)
            .map(|i| amp * (i as f32 * 0.31).sin())
            .collect()
    }

    #[test]
    fn silence_meter_is_flat_not_a_fake_breathe() {
        let quiet = vec![0.0f32; 320];
        let a = compute_bars(&quiet, 20, 0);
        let b = compute_bars(&quiet, 20, 17);
        assert_eq!(a, b, "silence must not fabricate jumping bars across frames");
        assert!(a.iter().all(|&v| (v - 0.08).abs() < 1e-5));
    }

    #[test]
    fn speech_meter_rises_above_idle() {
        let speech = tone(320, 0.22);
        let bars = compute_bars(&speech, 20, 0);
        assert!(
            bars.iter().any(|&v| v > 0.2),
            "close-mic speech should drive a live waveform, got {bars:?}"
        );
    }
}

#[cfg(test)]
mod resample_tests {
    use super::*;
    use std::time::Instant;

    /// The previous linear-interpolation path, kept only as the comparison baseline.
    fn linear_baseline(input: &[f32], ratio: f64, pos: &mut f64) -> Vec<i16> {
        let mut out = Vec::new();
        while *pos < input.len() as f64 - 1.0 {
            let i = *pos as usize;
            let frac = (*pos - i as f64) as f32;
            let s = input[i] * (1.0 - frac) + input[i + 1] * frac;
            out.push((s.clamp(-1.0, 1.0) * 32767.0) as i16);
            *pos += ratio;
        }
        *pos -= input.len() as f64;
        if *pos < 0.0 {
            *pos = 0.0;
        }
        out
    }

    fn sine(rate: u32, hz: f64, secs: f64, amp: f32) -> Vec<f32> {
        (0..(rate as f64 * secs) as usize)
            .map(|i| amp * (2.0 * std::f64::consts::PI * hz * i as f64 / rate as f64).sin() as f32)
            .collect()
    }

    fn rms_db(s: &[i16], skip: usize) -> f64 {
        let body = &s[skip..s.len() - skip];
        let ms = body.iter().map(|&v| (v as f64 / 32768.0).powi(2)).sum::<f64>() / body.len() as f64;
        10.0 * ms.max(1e-20).log10()
    }

    fn run_new(rate: u32, x: &[f32]) -> Vec<i16> {
        Resampler::new(rate as f64 / TARGET_RATE as f64).process(x)
    }

    fn run_old(rate: u32, x: &[f32]) -> Vec<i16> {
        linear_baseline(x, rate as f64 / TARGET_RATE as f64, &mut 0.0)
    }

    #[test]
    fn passband_is_flat() {
        for rate in [48_000u32, 44_100, 32_000] {
            for hz in [200.0, 1000.0, 3000.0, 5000.0, 6500.0] {
                let x = sine(rate, hz, 1.0, 0.5);
                let want = 20.0 * (0.5f64 / 2f64.sqrt()).log10();
                let got = rms_db(&run_new(rate, &x), 400);
                assert!((got - want).abs() < 0.3, "{rate}Hz {hz}Hz: {got:.2} dB vs {want:.2} dB");
            }
        }
    }

    #[test]
    fn out_of_band_tones_do_not_alias() {
        for rate in [48_000u32, 44_100] {
            for hz in [10_000.0, 12_000.0, 15_000.0, 20_000.0, 22_000.0] {
                let x = sine(rate, hz, 1.0, 0.5);
                let new = rms_db(&run_new(rate, &x), 400);
                let old = rms_db(&run_old(rate, &x), 400);
                println!("{rate}Hz in, {hz:>7.0}Hz tone: linear {old:>7.1} dB -> sinc {new:>7.1} dB");
                assert!(new < -70.0, "{rate}Hz {hz}Hz leaked at {new:.1} dB");
            }
        }
    }

    #[test]
    fn chunked_stream_matches_one_shot() {
        let x: Vec<f32> = (0..48_000)
            .map(|i| 0.3 * ((i as f32 * 0.07).sin() + (i as f32 * 0.91).sin()))
            .collect();
        for rate_ratio in [3.0, 2.75625] {
            let whole = Resampler::new(rate_ratio).process(&x);
            let mut r = Resampler::new(rate_ratio);
            let mut chunked = Vec::new();
            let mut i = 0;
            let mut n = 1;
            while i < x.len() {
                let end = (i + n).min(x.len());
                chunked.extend(r.process(&x[i..end]));
                i = end;
                n = (n * 7 + 3) % 1500 + 1;
            }
            // Trim points move the f64 position by an ulp, so allow 1 LSB.
            assert_eq!(whole.len(), chunked.len(), "ratio {rate_ratio}");
            let worst = whole.iter().zip(&chunked).map(|(a, b)| (*a as i32 - *b as i32).abs()).max();
            assert!(worst <= Some(1), "ratio {rate_ratio}: worst diff {worst:?}");
        }
    }

    #[test]
    fn output_length_tracks_input() {
        let out = run_new(48_000, &vec![0.1; 48_000]);
        assert!((out.len() as i64 - 16_000).abs() <= 20, "{}", out.len());
    }

    /// cargo test --release resample_bench -- --ignored --nocapture
    #[test]
    #[ignore]
    fn resample_bench() {
        for rate in [48_000u32, 44_100] {
            let secs = 60.0;
            let mut x = sine(rate, 440.0, secs, 0.3);
            for (i, v) in x.iter_mut().enumerate() {
                *v += 0.05 * ((i as f32 * 12.9898).sin() * 43758.545).fract();
            }
            let chunk = (rate / 100) as usize; // 10 ms audio callback
            let ratio = rate as f64 / TARGET_RATE as f64;

            let mut pos = 0.0;
            let t = Instant::now();
            let mut n_old = 0;
            for c in x.chunks(chunk) {
                n_old += linear_baseline(c, ratio, &mut pos).len();
            }
            let old = t.elapsed();

            let mut r = Resampler::new(ratio);
            let t = Instant::now();
            let mut n_new = 0;
            let mut worst = std::time::Duration::ZERO;
            for c in x.chunks(chunk) {
                let s = Instant::now();
                n_new += r.process(c).len();
                worst = worst.max(s.elapsed());
            }
            let new = t.elapsed();
            println!(
                "{rate}Hz, {secs}s audio: linear {old:?} ({:.4}% of one core) | sinc {new:?} ({:.4}% of one core), worst 10ms callback {worst:?} | out {n_old}/{n_new} samples",
                old.as_secs_f64() / secs * 100.0,
                new.as_secs_f64() / secs * 100.0,
            );
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{Leveler, Talk};

    #[test]
    fn a_key_click_is_not_talking_but_the_soft_end_of_a_word_is() {
        let tone = |db: f32| -> Vec<i16> {
            let peak = 32768.0 * 10f32.powf(db / 20.0) * std::f32::consts::SQRT_2;
            (0..160).map(|i| (peak * (i as f32 * 0.4).sin()) as i16).collect()
        };
        let (mut talk, mut leveler) = (Talk::default(), Leveler::new());
        // Levels in dB, one frame is 10 ms.
        let mut hear = |db: f32, frames: usize| -> Vec<bool> {
            (0..frames)
                .map(|_| {
                    let pcm = tone(db);
                    leveler.process(&pcm);
                    talk.hear(&pcm, leveler.voiced(), leveler.speech_db())
                })
                .collect()
        };
        hear(-65.0, 50);
        assert_eq!(hear(-25.0, 60).last(), Some(&true), "a voice");
        assert!(hear(-46.0, 5).iter().all(|&t| t), "its soft end");
        hear(-65.0, 80);
        let mut keys = hear(-22.0, 3);
        keys.extend(hear(-65.0, 8));
        keys.extend(hear(-20.0, 4));
        keys.extend(hear(-65.0, 20));
        assert!(keys.iter().all(|&t| !t), "two keys going up");
    }
}
