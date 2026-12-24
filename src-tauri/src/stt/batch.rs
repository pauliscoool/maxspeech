use serde::{Deserialize, Serialize};
use std::path::Path;
use std::time::Duration;

use crate::secrets;
use crate::stt::pick::{self, HeardWord};

#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct TranscriptionResult {
    pub text: String,
    pub speakers: Vec<SpeakerSegment>,
    pub duration_secs: f64,
    #[serde(skip)]
    pub words: Vec<HeardWord>,
}

#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct SpeakerSegment {
    pub speaker: String,
    pub text: String,
}

const BATCH_ATTEMPTS: u32 = 2;
/// Per-language models only improve the text, so a slow one must not hold it up.
const OWN_MODEL_WAIT: Duration = Duration::from_secs(8);

/// Per-request deadline: a fixed floor plus time to upload the WAV on a slow link.
pub fn request_timeout(bytes: usize) -> Duration {
    let audio_secs = (bytes / 32_000) as u64;
    Duration::from_secs((20 + audio_secs / 2).min(90))
}

/// POST the audio, retrying network errors, 408, 429 and 5xx once so a flaky
/// connection doesn't fail a dictation that would succeed a second later.
async fn send_with_retry(
    client: &reqwest::Client,
    url: &str,
    api_key: &str,
    mime: &str,
    data: &[u8],
) -> Result<reqwest::Response, reqwest::Error> {
    let mut attempt = 0;
    loop {
        attempt += 1;
        let res = client
            .post(url)
            .header("Authorization", format!("Token {}", api_key))
            .header("Content-Type", mime)
            .body(data.to_vec())
            .send()
            .await;
        let retryable = match &res {
            Ok(r) => {
                let c = r.status().as_u16();
                c == 408 || c == 429 || c >= 500
            }
            Err(_) => true,
        };
        if !retryable || attempt >= BATCH_ATTEMPTS {
            return res;
        }
        tokio::time::sleep(Duration::from_secs(attempt as u64)).await;
    }
}

pub async fn transcribe(
    file_path: &str,
) -> Result<TranscriptionResult, Box<dyn std::error::Error + Send + Sync>> {
    transcribe_with_language(file_path, "en").await
}

pub async fn transcribe_with_language(
    file_path: &str,
    language: &str,
) -> Result<TranscriptionResult, Box<dyn std::error::Error + Send + Sync>> {
    transcribe_with_language_and_keyterms(file_path, language, &[], &[]).await
}

/// Transcribe one dictation. Several picked languages are heard by mixed mode and by each
/// language's own model; [`pick::pick`] decides which text to use.
pub async fn transcribe_take(
    wav: &[u8],
    language: &str,
    language_hints: &[String],
    keyterms: &[String],
) -> Result<TranscriptionResult, Box<dyn std::error::Error + Send + Sync>> {
    let mixed = transcribe_bytes(wav, "audio/wav", language, language_hints, keyterms);
    if language != "multi" || language_hints.len() < 2 {
        return mixed.await;
    }
    let own = futures_util::future::join_all(language_hints.iter().take(pick::MAX_MODELS).map(|lang| async move {
        let call = transcribe_bytes(wav, "audio/wav", lang, &[], keyterms);
        tokio::time::timeout(OWN_MODEL_WAIT, call).await.ok()?.ok()
    }));
    let (mixed, own) = tokio::join!(mixed, own);
    let mixed = mixed?;
    let mut own: Vec<Option<TranscriptionResult>> = own;
    let words: Vec<&[HeardWord]> = own.iter().map(|r| r.as_ref().map_or(&[][..], |r| &r.words)).collect();
    let chosen = pick::pick(&mixed.words, &words, language_hints);
    Ok(chosen.and_then(|i| own[i].take()).unwrap_or(mixed))
}

pub async fn transcribe_with_language_and_keyterms(
    file_path: &str,
    language: &str,
    language_hints: &[String],
    keyterms: &[String],
) -> Result<TranscriptionResult, Box<dyn std::error::Error + Send + Sync>> {
    let data = tokio::fs::read(file_path).await?;
    let ext = Path::new(file_path)
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("wav");

    let mime = match ext {
        "mp3" => "audio/mpeg",
        "wav" => "audio/wav",
        "ogg" => "audio/ogg",
        "flac" => "audio/flac",
        "m4a" => "audio/mp4",
        "mp4" | "mkv" | "webm" => "video/mp4",
        _ => "audio/wav",
    };
    transcribe_bytes(&data, mime, language, language_hints, keyterms).await
}

async fn transcribe_bytes(
    data: &[u8],
    mime: &str,
    language: &str,
    language_hints: &[String],
    keyterms: &[String],
) -> Result<TranscriptionResult, Box<dyn std::error::Error + Send + Sync>> {
    let lang = if language.trim().is_empty() {
        "en"
    } else {
        language.trim()
    };
    let mut url = format!(
        "https://api.deepgram.com/v1/listen?model=nova-3&{}&punctuate=true&diarize=true&smart_format=true&numerals=false",
        crate::stt::deepgram::language_query(lang, language_hints)
    );
    for term in keyterms.iter().take(80) {
        let t = term.trim();
        if t.is_empty() {
            continue;
        }
        url.push_str("&keyterm=");
        url.push_str(&urlenc(t));
    }

    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(10))
        .timeout(request_timeout(data.len()))
        .build()?;
    let mut last_err: Option<String> = None;
    let mut body: Option<serde_json::Value> = None;

    for (i, api_key) in secrets::deepgram_key_candidates().into_iter().enumerate() {
        let resp = send_with_retry(&client, &url, &api_key, mime, data).await;

        match resp {
            Ok(resp) => {
                let status = resp.status();
                let json: serde_json::Value = resp.json().await.unwrap_or(serde_json::json!({}));
                if status.is_success() {
                    if i > 0 {
                        log::warn!("Deepgram batch auth failed with primary key; using app fallback");
                    }
                    body = Some(json);
                    break;
                }
                let err = json["err_msg"]
                    .as_str()
                    .or_else(|| json["error"].as_str())
                    .unwrap_or("Deepgram request failed")
                    .to_string();
                log::warn!("Deepgram batch attempt {} failed ({status}): {err}", i + 1);
                last_err = Some(err);
                // Retry on auth / forbidden; otherwise stop.
                if status.as_u16() != 401 && status.as_u16() != 403 {
                    break;
                }
            }
            Err(e) => {
                log::warn!("Deepgram batch attempt {} network error: {e}", i + 1);
                last_err = Some(e.to_string());
            }
        }
    }

    let body = body.ok_or_else(|| last_err.unwrap_or_else(|| "Deepgram API key not set".into()))?;

    let text = body["results"]["channels"][0]["alternatives"][0]["transcript"]
        .as_str()
        .unwrap_or("")
        .to_string();

    let duration_secs = body["metadata"]["duration"].as_f64().unwrap_or(0.0);

    // Extract speaker segments if diarization is present
    let mut speakers = Vec::new();
    let mut heard = Vec::new();
    if let Some(words) = body["results"]["channels"][0]["alternatives"][0]["words"].as_array() {
        let mut current_speaker = String::new();
        let mut current_text = String::new();
        for word in words {
            heard.push(HeardWord {
                language: word["language"].as_str().unwrap_or("").to_string(),
                text: word["word"].as_str().unwrap_or("").to_string(),
                confidence: word["confidence"].as_f64().unwrap_or(0.0),
                start: word["start"].as_f64().unwrap_or(0.0),
                end: word["end"].as_f64().unwrap_or(0.0),
            });
            let speaker = format!("Speaker {}", word["speaker"].as_i64().unwrap_or(0));
            let w = word["punctuated_word"]
                .as_str()
                .or(word["word"].as_str())
                .unwrap_or("");
            if speaker != current_speaker {
                if !current_text.is_empty() {
                    speakers.push(SpeakerSegment {
                        speaker: current_speaker.clone(),
                        text: current_text.trim().to_string(),
                    });
                }
                current_speaker = speaker;
                current_text = String::new();
            }
            current_text.push_str(w);
            current_text.push(' ');
        }
        if !current_text.is_empty() {
            speakers.push(SpeakerSegment {
                speaker: current_speaker,
                text: current_text.trim().to_string(),
            });
        }
    }

    Ok(TranscriptionResult {
        text,
        speakers,
        duration_secs,
        words: heard,
    })
}

pub fn export(format: &str, text: &str) -> Result<(), Box<dyn std::error::Error>> {
    let desktop = if let Some(d) = std::env::var_os("USERPROFILE") {
        std::path::Path::new(&d).join("Desktop")
    } else {
        std::path::PathBuf::from(".")
    };

    let timestamp = chrono::Local::now().format("%Y%m%d_%H%M%S");
    let filename = match format {
        "srt" => format!("maxspeech_{timestamp}.srt"),
        "md" => format!("maxspeech_{timestamp}.md"),
        _ => format!("maxspeech_{timestamp}.txt"),
    };

    let path = desktop.join(&filename);
    let content = match format {
        "md" => format!("# MaxSpeech Transcription\n\n{text}\n"),
        "srt" => {
            // Simple single-block SRT
            format!("1\n00:00:00,000 --> 99:59:59,999\n{text}\n")
        }
        _ => text.to_string(),
    };
    std::fs::write(&path, content)?;
    log::info!("Exported transcription to {}", path.display());
    Ok(())
}

fn urlenc(s: &str) -> String {
    let mut result = String::new();
    for byte in s.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                result.push(byte as char);
            }
            _ => {
                result.push_str(&format!("%{:02X}", byte));
            }
        }
    }
    result
}
