//! Local Remake cache: up to 10 recent dictation WAVs on disk (never a cloud archive).

use std::path::{Path, PathBuf};

pub const MAX_REMAKE_RECORDINGS: usize = 10;
pub const WAV_SAMPLE_RATE: u32 = 16_000;

pub fn recordings_dir() -> PathBuf {
    PathBuf::from(crate::store::data_dir()).join("recordings")
}

pub fn wav_path_for_history_id(id: i64) -> PathBuf {
    recordings_dir().join(format!("{id}.wav"))
}

/// Read back a file written by [`write_wav_i16`]: a fixed 44-byte header, then 16-bit mono samples.
pub fn read_wav_i16(path: &Path) -> std::io::Result<Vec<i16>> {
    let bytes = std::fs::read(path)?;
    let data = bytes.get(44..).unwrap_or_default();
    Ok(data.chunks_exact(2).map(|c| i16::from_le_bytes([c[0], c[1]])).collect())
}

/// Write mono PCM i16 as a standard WAV (16-bit, little-endian).
pub fn write_wav_i16(path: &Path, samples: &[i16], sample_rate: u32) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::write(path, wav_bytes(samples, sample_rate))
}

/// The same WAV in memory, for uploads that must not leave audio on disk.
pub fn wav_bytes(samples: &[i16], sample_rate: u32) -> Vec<u8> {
    let data_bytes = samples.len() * 2;
    let mut out = Vec::with_capacity(44 + data_bytes);
    // RIFF header
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data_bytes as u32).to_le_bytes());
    out.extend_from_slice(b"WAVE");
    // fmt chunk
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes()); // PCM chunk size
    out.extend_from_slice(&1u16.to_le_bytes()); // audio format = PCM
    out.extend_from_slice(&1u16.to_le_bytes()); // channels
    out.extend_from_slice(&sample_rate.to_le_bytes());
    out.extend_from_slice(&(sample_rate * 2).to_le_bytes()); // byte rate
    out.extend_from_slice(&2u16.to_le_bytes()); // block align
    out.extend_from_slice(&16u16.to_le_bytes()); // bits per sample
    // data chunk
    out.extend_from_slice(b"data");
    out.extend_from_slice(&(data_bytes as u32).to_le_bytes());
    out.extend(samples.iter().flat_map(|s| s.to_le_bytes()));
    out
}

pub fn delete_recording_file(path: &str) {
    if path.is_empty() {
        return;
    }
    let _ = std::fs::remove_file(path);
}
