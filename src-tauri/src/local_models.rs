//! On-device models: size shown before download, resumable download with SHA-256 check, delete.
//! Cloud speech/cleanup stays the fallback whenever these are missing or fail.
//! Keep the manifest in step with Android `LocalModels.kt`.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};

use futures_util::StreamExt;
use serde::Serialize;
use sha2::{Digest, Sha256};
use tauri::Emitter;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

pub struct ModelFile {
    pub name: &'static str,
    pub url: &'static str,
    pub bytes: u64,
    /// LFS files carry a SHA-256 on Hugging Face; small git files (tokens.txt) are size-checked only.
    pub sha256: Option<&'static str>,
}

/// NVIDIA Parakeet TDT 0.6B v3 (int8, sherpa-onnx): English + 24 European languages.
/// Whisper small (99 languages) ran at real time on a 4-core laptop; Parakeet is ~5x faster.
/// Pinned commit, never `main`: the owner replaced the encoder there twice and every download then failed its size check.
pub const SPEECH: &[ModelFile] = &[
    ModelFile {
        name: "encoder.int8.onnx",
        url: "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/ed5d745623472f97cfc2e6c2916ee248798fc5a8/encoder.int8.onnx",
        bytes: 652_282_294,
        sha256: Some("1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479"),
    },
    ModelFile {
        name: "decoder.int8.onnx",
        url: "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/ed5d745623472f97cfc2e6c2916ee248798fc5a8/decoder.int8.onnx",
        bytes: 11_845_274,
        sha256: Some("0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
    },
    ModelFile {
        name: "joiner.int8.onnx",
        url: "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/ed5d745623472f97cfc2e6c2916ee248798fc5a8/joiner.int8.onnx",
        bytes: 6_355_277,
        sha256: Some("cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
    },
    ModelFile {
        name: "tokens.txt",
        url: "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/ed5d745623472f97cfc2e6c2916ee248798fc5a8/tokens.txt",
        bytes: 93_939,
        sha256: None,
    },
];

/// sherpa-onnx runtime DLLs (v2.0.3, MT, matches the `sherpa-onnx` crate), unpacked on first use.
#[cfg(windows)]
pub const ENGINE: &[ModelFile] = &[ModelFile {
    name: "sherpa-onnx-v2.0.3-win-x64-shared-MT-Release-lib.tar.bz2",
    url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-v2.0.3-win-x64-shared-MT-Release-lib.tar.bz2",
    bytes: 8_551_938,
    sha256: Some("61a0b0371b54554c65068f994c83de482e78928fa9d0b7dfb7c35a451595e7fb"),
}];
/// Built into the app elsewhere.
#[cfg(not(windows))]
pub const ENGINE: &[ModelFile] = &[];

/// Languages Parakeet v3 transcribes; anything else stays on the cloud.
pub const LANGUAGES: &[&str] = &[
    "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt",
    "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk",
];

pub fn supports_language(code: &str) -> bool {
    let base = code.split(['-', '_']).next().unwrap_or("").to_ascii_lowercase();
    LANGUAGES.contains(&base.as_str())
}

fn all_files() -> impl Iterator<Item = &'static ModelFile> {
    SPEECH.iter().chain(ENGINE.iter())
}

pub fn models_dir() -> PathBuf {
    PathBuf::from(crate::store::data_dir()).join("models")
}

pub fn path_of(file: &ModelFile) -> PathBuf {
    models_dir().join(file.name)
}

/// Named after the expected checksum, so a half download of another version is never resumed.
fn part_of(file: &ModelFile) -> PathBuf {
    models_dir().join(format!("{}.{}.part", file.name, file.sha256.map_or("0", |h| &h[..8])))
}

fn complete(file: &ModelFile) -> bool {
    std::fs::metadata(path_of(file)).map(|m| m.len() == file.bytes).unwrap_or(false)
}

pub fn installed() -> bool {
    all_files().all(complete)
}

pub fn engine_dir() -> PathBuf {
    models_dir().join("engine")
}

/// Unpack the runtime DLLs next to the models (Windows' own tar.exe reads .tar.bz2).
pub fn ensure_engine() -> Result<PathBuf, String> {
    let dir = engine_dir();
    if ENGINE.is_empty() || (dir.join("sherpa-onnx-c-api.dll").exists() && dir.join("onnxruntime.dll").exists()) {
        return Ok(dir);
    }
    if !ENGINE.iter().all(complete) {
        return Err("The on-device engine is not downloaded.".into());
    }
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let tar = std::env::var("SystemRoot")
        .map(|r| PathBuf::from(r).join("System32").join("tar.exe"))
        .unwrap_or_else(|_| PathBuf::from(r"C:\Windows\System32\tar.exe"));
    let mut cmd = std::process::Command::new(tar);
    cmd.arg("-xjf")
        .arg(path_of(&ENGINE[0]))
        .arg("-C")
        .arg(&dir)
        .arg("--strip-components=2");
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    let out = cmd.output().map_err(|e| format!("Could not unpack the engine: {e}"))?;
    if !out.status.success() || !dir.join("sherpa-onnx-c-api.dll").exists() {
        return Err(format!(
            "Could not unpack the engine: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ));
    }
    Ok(dir)
}

static DOWNLOADING: AtomicBool = AtomicBool::new(false);
static CANCEL: AtomicBool = AtomicBool::new(false);

#[derive(Serialize, Clone)]
pub struct Status {
    pub total_bytes: u64,
    pub installed_bytes: u64,
    pub installed: bool,
    pub downloading: bool,
}

pub fn status() -> Status {
    let total_bytes = all_files().map(|f| f.bytes).sum();
    let installed_bytes = all_files().filter(|f| complete(f)).map(|f| f.bytes).sum();
    Status {
        total_bytes,
        installed_bytes,
        installed: installed_bytes == total_bytes,
        downloading: DOWNLOADING.load(Ordering::SeqCst),
    }
}

#[derive(Serialize, Clone)]
struct Progress {
    done: u64,
    total: u64,
}

pub fn cancel() {
    CANCEL.store(true, Ordering::SeqCst);
}

/// Download every missing file, resuming `.part` files, emitting `local-model-progress`.
pub async fn download(app: &tauri::AppHandle) -> Result<(), String> {
    if DOWNLOADING.swap(true, Ordering::SeqCst) {
        return Err(crate::i18n::t("fast_busy"));
    }
    CANCEL.store(false, Ordering::SeqCst);
    let result = download_all(app).await;
    DOWNLOADING.store(false, Ordering::SeqCst);
    result.map_err(|e| {
        if CANCEL.load(Ordering::SeqCst) {
            return crate::i18n::t("fast_cancelled");
        }
        log::warn!("Fast Speech download failed: {e}");
        crate::i18n::t("fast_failed")
    })
}

/// Drop half downloads that belong to another version of a file.
fn remove_stale_parts(dir: &std::path::Path) {
    let current: Vec<_> = all_files().filter_map(|f| part_of(f).file_name().map(|n| n.to_owned())).collect();
    for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let name = entry.file_name();
        if name.to_string_lossy().ends_with(".part") && !current.contains(&name) {
            let _ = std::fs::remove_file(entry.path());
        }
    }
}

async fn download_all(app: &tauri::AppHandle) -> Result<(), String> {
    tokio::fs::create_dir_all(models_dir()).await.map_err(|e| e.to_string())?;
    remove_stale_parts(&models_dir());
    let total: u64 = all_files().map(|f| f.bytes).sum();
    let mut done: u64 = all_files().filter(|f| complete(f)).map(|f| f.bytes).sum();
    let client = reqwest::Client::builder()
        .connect_timeout(std::time::Duration::from_secs(15))
        .build()
        .map_err(|e| e.to_string())?;
    for file in all_files().filter(|f| !complete(f)) {
        download_file(app, &client, file, &mut done, total).await?;
    }
    let _ = app.emit("local-model-progress", Progress { done: total, total });
    Ok(())
}

async fn download_file(
    app: &tauri::AppHandle,
    client: &reqwest::Client,
    file: &ModelFile,
    done: &mut u64,
    total: u64,
) -> Result<(), String> {
    let part = part_of(file);
    // Resume: hash what is already on disk, then ask for the rest.
    let mut hasher = Sha256::new();
    let mut have: u64 = 0;
    if let Ok(mut f) = tokio::fs::File::open(&part).await {
        let mut buf = vec![0u8; 1 << 20];
        loop {
            let n = f.read(&mut buf).await.map_err(|e| e.to_string())?;
            if n == 0 {
                break;
            }
            hasher.update(&buf[..n]);
            have += n as u64;
        }
    }
    if have > file.bytes {
        let _ = tokio::fs::remove_file(&part).await;
        hasher = Sha256::new();
        have = 0;
    }
    if have == file.bytes {
        // Finished but never renamed: nothing left to ask for (the server answers 416).
        *done += have;
        return finish(&part, file, have, hasher).await;
    }
    let mut req = client.get(file.url);
    if have > 0 {
        req = req.header(reqwest::header::RANGE, format!("bytes={have}-"));
    }
    let resp = req.send().await.map_err(|e| format!("Download failed: {e}"))?;
    let status = resp.status();
    if have > 0 && status == reqwest::StatusCode::OK {
        // Server ignored the range: start this file over.
        hasher = Sha256::new();
        have = 0;
    } else if !status.is_success() {
        return Err(format!("Download failed ({status}) for {}", file.name));
    }
    let mut out = tokio::fs::OpenOptions::new()
        .create(true)
        .write(true)
        .append(have > 0)
        .truncate(have == 0)
        .open(&part)
        .await
        .map_err(|e| e.to_string())?;
    *done += have;
    let mut stream = resp.bytes_stream();
    let mut last_emit = 0u64;
    while let Some(chunk) = stream.next().await {
        if CANCEL.load(Ordering::SeqCst) {
            return Err("Download cancelled.".into());
        }
        let chunk = chunk.map_err(|e| format!("Download interrupted: {e}"))?;
        out.write_all(&chunk).await.map_err(|e| e.to_string())?;
        hasher.update(&chunk);
        have += chunk.len() as u64;
        *done += chunk.len() as u64;
        if *done - last_emit > 2_000_000 {
            last_emit = *done;
            let _ = app.emit("local-model-progress", Progress { done: *done, total });
        }
    }
    out.flush().await.map_err(|e| e.to_string())?;
    drop(out);
    finish(&part, file, have, hasher).await
}

/// Check size and checksum, then give the file its real name.
async fn finish(part: &std::path::Path, file: &ModelFile, have: u64, hasher: Sha256) -> Result<(), String> {
    if have != file.bytes {
        return Err(format!("{} is incomplete ({have} of {} bytes). Try again to resume.", file.name, file.bytes));
    }
    if let Some(want) = file.sha256 {
        let got = format!("{:x}", hasher.finalize());
        if got != want {
            let _ = tokio::fs::remove_file(part).await;
            return Err(format!("{} failed its checksum and was removed. Try again.", file.name));
        }
    }
    tokio::fs::rename(part, path_of(file)).await.map_err(|e| e.to_string())
}

pub fn delete() -> Result<(), String> {
    if DOWNLOADING.load(Ordering::SeqCst) {
        return Err(crate::i18n::t("fast_cancel_first"));
    }
    crate::local_stt::unload();
    match std::fs::remove_dir_all(models_dir()) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn manifest_is_pinned_https_with_unique_names() {
        let mut names = std::collections::HashSet::new();
        for f in all_files() {
            assert!(
                f.url.starts_with("https://huggingface.co/csukuangfj/")
                    || f.url.starts_with("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/"),
                "{}",
                f.url
            );
            assert!(f.url.ends_with(f.name), "{}", f.url);
            assert!(!f.url.contains("/resolve/main/"), "pin a commit, not main: {}", f.url);
            assert!(names.insert(f.name), "duplicate {}", f.name);
            assert!(f.bytes > 0);
            if let Some(h) = f.sha256 {
                assert_eq!(h.len(), 64);
            }
        }
    }

    #[test]
    fn only_parts_of_other_versions_are_removed() {
        let dir = std::env::temp_dir().join(format!("maxspeech-parts-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let current = dir.join(part_of(&SPEECH[0]).file_name().unwrap());
        for p in [&current, &dir.join("encoder.int8.onnx.part"), &dir.join("tokens.txt")] {
            std::fs::write(p, "x").unwrap();
        }
        remove_stale_parts(&dir);
        assert!(current.exists() && dir.join("tokens.txt").exists());
        assert!(!dir.join("encoder.int8.onnx.part").exists());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn offline_languages_cover_english_and_slavic_picks() {
        for code in ["en", "en-US", "ru", "uk", "bg", "de"] {
            assert!(supports_language(code), "{code}");
        }
        for code in ["zh", "ja", "hi", "multi"] {
            assert!(!supports_language(code), "{code}");
        }
    }
}
