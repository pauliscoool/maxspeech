//! Google / GitHub sign-in return path (RFC 8252 loopback): listen on 127.0.0.1:<random port>, take the one
//! browser redirect to /callback, hand its query string to the web view. The code in it is useless without
//! the PKCE verifier that only the web view holds.

use std::io::{BufRead, BufReader, Write};
use std::net::TcpListener;
use std::sync::Mutex;
use std::time::{Duration, Instant};

static LISTENER: Mutex<Option<TcpListener>> = Mutex::new(None);
const WAIT: Duration = Duration::from_secs(300);
const DONE_PAGE: &str = "<!doctype html><meta charset=utf-8><title>MaxSpeech</title>\
<body style=\"font:16px system-ui;background:#18181b;color:#e4e4e7;padding:2rem\">\
<p>You can close this tab and go back to MaxSpeech.</p>";

#[tauri::command]
pub fn oauth_loopback_listen() -> Result<u16, String> {
    let listener = TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
    let port = listener.local_addr().map_err(|e| e.to_string())?.port();
    *LISTENER.lock().map_err(|e| e.to_string())? = Some(listener);
    Ok(port)
}

/// Waits (up to 5 minutes) for GET /callback?... and returns the query string.
#[tauri::command]
pub async fn oauth_loopback_wait() -> Result<String, String> {
    let listener = LISTENER
        .lock()
        .map_err(|e| e.to_string())?
        .take()
        .ok_or("Sign-in was not started")?;
    tauri::async_runtime::spawn_blocking(move || accept_callback(listener))
        .await
        .map_err(|e| e.to_string())?
}

fn accept_callback(listener: TcpListener) -> Result<String, String> {
    listener.set_nonblocking(true).map_err(|e| e.to_string())?;
    let deadline = Instant::now() + WAIT;
    loop {
        match listener.accept() {
            Ok((mut stream, _)) => {
                stream.set_nonblocking(false).map_err(|e| e.to_string())?;
                stream.set_read_timeout(Some(Duration::from_secs(5))).ok();
                let mut line = String::new();
                BufReader::new(&stream).read_line(&mut line).map_err(|e| e.to_string())?;
                // "GET /callback?code=...&state=... HTTP/1.1"; anything else (favicon, probes) is ignored.
                let target = line.split_whitespace().nth(1).unwrap_or("");
                let Some(query) = target.strip_prefix("/callback?") else {
                    let _ = stream.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                    continue;
                };
                let response = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    DONE_PAGE.len(),
                    DONE_PAGE
                );
                let _ = stream.write_all(response.as_bytes());
                return Ok(query.to_string());
            }
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                if Instant::now() > deadline {
                    return Err("Sign-in timed out".into());
                }
                std::thread::sleep(Duration::from_millis(100));
            }
            Err(e) => return Err(e.to_string()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpStream;

    #[test]
    fn returns_the_callback_query_and_skips_other_requests() {
        let port = oauth_loopback_listen().unwrap();
        let listener = LISTENER.lock().unwrap().take().unwrap();
        let client = std::thread::spawn(move || {
            let mut probe = TcpStream::connect(("127.0.0.1", port)).unwrap();
            probe.write_all(b"GET /favicon.ico HTTP/1.1\r\n\r\n").unwrap();
            let mut real = TcpStream::connect(("127.0.0.1", port)).unwrap();
            real.write_all(b"GET /callback?code=abc&state=xyz HTTP/1.1\r\n\r\n").unwrap();
        });
        assert_eq!(accept_callback(listener).unwrap(), "code=abc&state=xyz");
        client.join().unwrap();
    }
}
