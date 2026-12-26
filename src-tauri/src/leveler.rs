//! One steady voice level however far the speaker is from the mic: for the cloud models, the
//! recording, the bars and every "did anyone speak" check. The on-device model gets the same
//! stretch of the untouched mic: it evens out loudness itself, and any gain cost it words.
//! Tracks the room's noise floor and the voice's level, and holds the voice at `TARGET_DB`.
//! Nothing is ever muted: between phrases the gain only steps back, so soft words survive.
//! Same rules as Android `VoiceLeveler.kt`: change both.

use std::collections::VecDeque;

/// 10 ms at 16 kHz.
const FRAME: usize = 160;
const TARGET_DB: f32 = -20.0;
const MAX_GAIN_DB: f32 = 40.0;
const MIN_GAIN_DB: f32 = -12.0;
const PAUSE_DB: f32 = -15.0;
/// Room noise between phrases is never lifted above this: it has to stay under the "no voice"
/// levels in `recovery` and `local_stt`, which expect a quiet pause.
const ROOM_DB: f32 = -48.0;
/// Each take starts out expecting a far voice: a loud one is caught within a few frames,
/// a quiet one would take a second to climb up to. Lower than this, a rustle in an empty room
/// comes out loud enough for the on-device model to invent words from.
const START_DB: f32 = -42.0;
const LOUDER: f32 = 0.4;
const QUIETER: f32 = 0.012;
const PAUSE_FALL_DB: f32 = 0.06;
/// Speech dips to the room's own level between syllables, so the quietest frame of the last
/// 2 s is the noise floor even while someone talks.
const FLOOR_FRAMES: usize = 200;
/// Voice is judged on ~30 ms of sound: single 10 ms frames of fan noise jump about too much
/// to tell from a faint voice.
const SMOOTH: f32 = 0.35;
const ABOVE_NOISE_DB: f32 = 7.0;
/// A voice this close to the noise is easily missed, so the step back between phrases shrinks.
const NOISY_DB: f32 = 10.0;
const FAINTEST_VOICE_DB: f32 = -65.0;
/// Below one 16-bit step: a driver still waking up or a noise gate, not the sound of the room.
const DIGITAL_SILENCE_DB: f32 = -90.0;
/// A take can open mid-word, before its room was heard; a far first word then passes for room
/// noise. So the last take's room counts for the first 0.5 s, or this guess if there was none.
const ROOM_GUESS_DB: f32 = -52.0;
const ROOM_KNOWN_FRAMES: usize = 50;
/// Someone else across the room while the user talks close to the mic.
const OTHER_VOICE_DB: f32 = 30.0;
/// 350 ms: covers the gaps inside a phrase and its trailing-off end.
const HANG_FRAMES: u32 = 35;

pub struct Leveler {
    speech_db: f32,
    noise_db: f32,
    last_room_db: f32,
    power: f32,
    recent: VecDeque<f32>,
    /// The last frame had sound in it, however quiet.
    live: bool,
    hang: u32,
    voiced: bool,
    heard: bool,
    gain_db: f32,
    pending: Vec<i16>,
}

impl Leveler {
    pub fn new() -> Self {
        Self {
            speech_db: START_DB,
            noise_db: 0.0,
            last_room_db: ROOM_GUESS_DB,
            power: 0.0,
            recent: VecDeque::with_capacity(FLOOR_FRAMES + 1),
            live: false,
            hang: 0,
            voiced: false,
            heard: false,
            gain_db: TARGET_DB - START_DB + PAUSE_DB,
            pending: Vec::with_capacity(FRAME * 2),
        }
    }

    /// `room_db`: what [`Self::room_db`] said after the last take.
    pub fn in_room(room_db: Option<f32>) -> Self {
        Self { last_room_db: room_db.unwrap_or(ROOM_GUESS_DB), ..Self::new() }
    }

    /// The room's noise, once enough of this take was heard to know it.
    pub fn room_db(&self) -> Option<f32> {
        (self.recent.len() >= ROOM_KNOWN_FRAMES).then_some(self.noise_db)
    }

    /// Level 16 kHz audio. Up to 10 ms is held back until the next call or `flush`.
    pub fn process(&mut self, input: &[i16]) -> Vec<i16> {
        self.pending.extend_from_slice(input);
        let whole = self.pending.len() / FRAME * FRAME;
        let mut out: Vec<i16> = self.pending.drain(..whole).collect();
        for frame in out.chunks_mut(FRAME) {
            self.level_frame(frame);
        }
        out
    }

    pub fn flush(&mut self) -> Vec<i16> {
        let mut rest = std::mem::take(&mut self.pending);
        if !rest.is_empty() {
            self.level_frame(&mut rest);
        }
        rest
    }

    /// The last frame was speech (ignores the hangover).
    pub fn voiced(&self) -> bool {
        self.voiced
    }

    /// Inside a phrase, short gaps included.
    pub fn in_phrase(&self) -> bool {
        self.hang > 0
    }

    pub fn speech_db(&self) -> f32 {
        self.speech_db
    }

    pub fn noise_db(&self) -> f32 {
        self.noise_db
    }

    fn level_frame(&mut self, frame: &mut [i16]) {
        let power = frame.iter().map(|&s| (s as f32 / 32768.0).powi(2)).sum::<f32>() / frame.len() as f32;
        self.power = if self.recent.is_empty() { power } else { self.power + (power - self.power) * SMOOTH };
        let (db, smooth_db) = (to_db(power), to_db(self.power));

        // The first frame after silence is still partly silent.
        let was_live = std::mem::replace(&mut self.live, db > DIGITAL_SILENCE_DB);
        if self.live && was_live {
            self.recent.push_back(smooth_db);
            if self.recent.len() > FLOOR_FRAMES {
                self.recent.pop_front();
            }
            self.noise_db = self.recent.iter().copied().fold(f32::INFINITY, f32::min);
        }
        let room = if self.recent.len() < ROOM_KNOWN_FRAMES { self.noise_db.min(self.last_room_db) } else { self.noise_db };

        self.voiced = smooth_db > (room + ABOVE_NOISE_DB).max(FAINTEST_VOICE_DB)
            && db > self.speech_db - OTHER_VOICE_DB;
        if self.voiced {
            self.hang = HANG_FRAMES;
            self.heard = true;
            self.speech_db += (db - self.speech_db) * if db > self.speech_db { LOUDER } else { QUIETER };
        } else if self.hang > 0 {
            self.hang -= 1;
        } else if self.speech_db > START_DB {
            // The speaker may have moved away: let a quieter voice in again.
            self.speech_db -= PAUSE_FALL_DB;
        }

        let from = self.gain_db;
        let gain = (TARGET_DB - self.speech_db).clamp(MIN_GAIN_DB, MAX_GAIN_DB);
        self.gain_db = gain;
        if self.hang == 0 {
            let quiet = (gain + PAUSE_DB).min((ROOM_DB - self.noise_db).max(0.0));
            let step = if self.heard { ((self.speech_db - self.noise_db - NOISY_DB) * 2.0).max(0.0) } else { f32::INFINITY };
            self.gain_db = quiet.max(gain - step);
        }
        let n = frame.len() as f32;
        for (i, s) in frame.iter_mut().enumerate() {
            let db = from + (self.gain_db - from) * (i + 1) as f32 / n;
            let x = *s as f32 / 32768.0 * 10f32.powf(db / 20.0);
            *s = (soft_limit(x) * 32767.0) as i16;
        }
    }
}

fn to_db(power: f32) -> f32 {
    10.0 * power.max(1e-10).log10()
}

fn soft_limit(x: f32) -> f32 {
    if x.abs() <= 0.9 {
        x
    } else {
        x.signum() * (0.9 + 0.1 * ((x.abs() - 0.9) / 0.1).tanh())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Syllables (120 ms on, 60 ms off) at a peak level in dBFS, over steady room noise.
    fn speech(secs: f32, level_db: f32, noise_db: f32) -> Vec<i16> {
        let (amp, noise) = (10f32.powf(level_db / 20.0), 10f32.powf(noise_db / 20.0));
        let mut seed = 1u32;
        (0..(secs * 16_000.0) as usize)
            .map(|i| {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                let hiss = (seed >> 16) as f32 / 32768.0 - 1.0;
                let on = i % 2880 < 1920;
                let voice = if on { amp * (i as f32 * 0.31).sin() } else { 0.0 };
                ((voice + noise * hiss) * 32767.0) as i16
            })
            .collect()
    }

    /// The on-device model gets the untouched mic at positions found in the leveled audio.
    #[test]
    fn output_lines_up_with_the_mic_sample_for_sample() {
        let mut mic = vec![0i16; 16_000];
        for i in [777, 5_000, 15_999] {
            mic[i] = 300;
        }
        let mut l = Leveler::new();
        let mut out: Vec<i16> = mic.chunks(441).flat_map(|c| l.process(c)).collect();
        out.extend(l.flush());
        let spots = |s: &[i16]| s.iter().enumerate().filter(|(_, v)| **v != 0).map(|(i, _)| i).collect::<Vec<_>>();
        assert_eq!((out.len(), spots(&out)), (mic.len(), spots(&mic)));
    }

    fn rms_db(s: &[i16]) -> f32 {
        let e = s.iter().map(|&v| (v as f32 / 32768.0).powi(2)).sum::<f32>() / s.len() as f32;
        10.0 * e.max(1e-10).log10()
    }

    const NOTHING: f32 = -100.0;

    #[test]
    fn near_and_far_voices_come_out_equally_loud() {
        let levels: Vec<f32> = [-10.0, -25.0, -40.0, -50.0]
            .iter()
            .map(|&db| rms_db(&Leveler::new().process(&speech(3.0, db, -75.0))[16_000..]))
            .collect();
        let (lo, hi) = levels.iter().fold((0f32, -99f32), |(l, h), &v| (l.min(v), h.max(v)));
        assert!(hi - lo < 3.0, "40 dB apart at the mic, still {:.1} dB apart: {levels:?}", hi - lo);
        assert!((-26.0..-16.0).contains(&lo), "{levels:?}");
    }

    #[test]
    fn walking_away_mid_take_keeps_the_level() {
        let mut l = Leveler::new();
        let near = l.process(&speech(4.0, -15.0, -75.0));
        let far = l.process(&speech(6.0, -42.0, -75.0));
        let diff = rms_db(&near[32_000..]) - rms_db(&far[64_000..]);
        assert!(diff.abs() < 4.0, "far part is {diff:.1} dB quieter");
    }

    #[test]
    fn far_first_word_is_loud_enough_to_count_as_voice() {
        let word = Leveler::new().process(&speech(0.5, -50.0, -75.0));
        assert!(crate::pipeline::recovery::has_voice(&word), "{:.1} dB", rms_db(&word));
    }

    /// The mic is live from the first frame now, so a take can open in the middle of a word.
    #[test]
    fn a_far_word_that_opens_the_take_counts_when_the_room_is_known() {
        let mut before = Leveler::new();
        before.process(&speech(1.0, NOTHING, -68.0));
        // One 350 ms syllable with no dip in it to learn the room from.
        let word: Vec<i16> = speech(0.12, -46.0, -68.0).repeat(3);
        assert!(crate::pipeline::recovery::has_voice(&Leveler::in_room(before.room_db()).process(&word)));
        assert!(!crate::pipeline::recovery::has_voice(&Leveler::new().process(&word)));
    }

    /// Intel laptop mics send zeros for 500 ms after they open; that is not a -100 dB room.
    #[test]
    fn a_mic_that_wakes_up_silent_does_not_turn_the_room_into_voice() {
        for noise in [-65.0, -56.0, -48.0] {
            let mut take = vec![0i16; 8_000 + 37];
            take.extend(speech(3.0, NOTHING, noise));
            let mut l = Leveler::new();
            let out = l.process(&take);
            assert!(!crate::pipeline::recovery::has_voice(&out), "room {noise} came out at {:.1} dB", rms_db(&out));
            assert!((l.noise_db() - noise).abs() < 8.0, "room {noise} measured as {:.0}", l.noise_db());
        }
    }

    #[test]
    fn a_silent_room_or_a_fan_is_not_turned_into_voice() {
        for noise in [NOTHING, -75.0, -60.0, -48.0] {
            let out = Leveler::new().process(&speech(4.0, NOTHING, noise));
            assert!(!crate::pipeline::recovery::has_voice(&out), "noise {noise} came out at {:.1} dB", rms_db(&out));
        }
    }

    #[test]
    fn a_faint_rustle_in_an_empty_room_is_not_voice() {
        let out = Leveler::new().process(&speech(1.0, -62.0, -80.0));
        assert!(!crate::pipeline::recovery::has_voice(&out), "{:.1} dB", rms_db(&out));
    }

    #[test]
    fn pauses_after_far_speech_stay_quiet_enough_to_cut_at() {
        let mut l = Leveler::new();
        l.process(&speech(3.0, -45.0, -68.0));
        let pause = l.process(&speech(1.5, NOTHING, -68.0));
        assert!(rms_db(&pause[8_000..]) < -43.5, "{:.1} dB", rms_db(&pause[8_000..]));
    }

    #[test]
    fn a_much_quieter_voice_right_after_the_user_is_not_followed() {
        let mut l = Leveler::new();
        l.process(&speech(3.0, -12.0, -80.0));
        let other = l.process(&speech(1.0, -50.0, -80.0));
        assert!(rms_db(&other) < -40.0, "{:.1} dB", rms_db(&other));
    }

    #[test]
    fn voiced_drops_when_speech_stops_while_the_phrase_stays_open() {
        let mut l = Leveler::new();
        l.process(&speech(0.1, NOTHING, -75.0));
        l.process(&speech(1.0, -20.0, -75.0)[..1920]);
        assert!(l.voiced());
        l.process(&[0; 320]);
        assert!(!l.voiced() && l.in_phrase());
    }

    #[test]
    fn chunk_sizes_do_not_change_the_result_and_flush_loses_nothing() {
        let x = speech(1.0, -30.0, -70.0);
        let x = &x[..x.len() - 37];
        let mut a = Leveler::new();
        let mut whole = a.process(x);
        whole.extend(a.flush());
        let mut b = Leveler::new();
        let mut parts: Vec<i16> = x.chunks(73).flat_map(|c| b.process(c)).collect();
        parts.extend(b.flush());
        assert_eq!(whole.len(), x.len());
        assert!(whole == parts);
    }
}
