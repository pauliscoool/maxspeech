//! Windows in-app update: download the NSIS installer, then hand off to a
//! detached reinstaller so MaxSpeech can fully quit before files are replaced.
//!
//! Tauri's built-in `install()` ShellExecutes the setup while this process is
//! still alive (and often still in a WebView2 job). The installer then cannot
//! overwrite `maxspeech.exe`, or it gets killed when we exit. The reinstaller
//! is a copy of this binary with a different name so NSIS will not task-kill it.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

use tauri::{AppHandle, Emitter, Manager};
use tauri_plugin_updater::UpdaterExt;

pub const WEBSITE_WINDOWS: &str = "https://maxspeech.maximus-dev.com/#download";
pub const UPDATE_FAILED_MESSAGE: &str = "The update didn't go through. Please install the latest version from https://maxspeech.maximus-dev.com";

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
#[cfg(windows)]
const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;
#[cfg(windows)]
const CREATE_BREAKAWAY_FROM_JOB: u32 = 0x0100_0000;

/// If this process was launched as the reinstaller, run that path and exit.
pub fn run_if_reinstaller() {
    let args: Vec<String> = std::env::args().collect();
    if !args.iter().any(|a| a == "--apply-update") {
        return;
    }
    let code = match apply_update_helper(&args) {
        Ok(()) => 0,
        Err(e) => {
            append_update_log(&format!("reinstaller failed: {e}"));
            show_update_failed_dialog();
            let _ = open_website();
            1
        }
    };
    std::process::exit(code);
}

/// Downloads the newest version from our server (the plugin checks its signature
/// against the key in tauri.conf.json), then hands it to the reinstaller.
#[tauri::command]
pub async fn install_update(app: AppHandle) -> Result<(), String> {
    let result = install_update_inner(&app).await;
    if let Err(e) = &result {
        append_update_log(&format!("update failed: {e}"));
    }
    result
}

async fn install_update_inner(app: &AppHandle) -> Result<(), String> {
    let update = app
        .updater()
        .map_err(|e| e.to_string())?
        .check()
        .await
        .map_err(|e| format!("Update check failed: {e}"))?
        .ok_or("You're already on the latest version.")?;
    append_update_log(&format!("downloading {} from {}", update.version, update.download_url));

    let mut received = 0u64;
    let mut last_pct = -1;
    let bytes = update
        .download(
            |chunk, total| {
                received += chunk as u64;
                let Some(total) = total.filter(|t| *t > 0) else { return };
                let pct = (received * 100 / total).min(99) as i32;
                if pct != last_pct {
                    last_pct = pct;
                    let _ = app.emit("installer-download-progress", pct);
                }
            },
            || {},
        )
        .await
        .map_err(|e| format!("Download failed: {e}"))?;

    #[cfg(windows)]
    {
        let dir = std::env::temp_dir().join(format!("MaxSpeech-update-{}", std::process::id()));
        std::fs::create_dir_all(&dir).map_err(|e| format!("Could not write installer: {e}"))?;
        let path = dir.join("MaxSpeech_x64-setup.exe");
        std::fs::write(&path, &bytes).map_err(|e| format!("Could not write installer: {e}"))?;
        let _ = app.emit("installer-download-progress", 100);
        tokio::time::sleep(Duration::from_millis(400)).await;
        spawn_reinstaller(&path)?;
        for (_, w) in app.webview_windows() {
            let _ = w.hide();
        }
        // Let the helper open a wait-handle on this PID, then quit so NSIS can
        // overwrite the binary.
        tokio::time::sleep(Duration::from_millis(800)).await;
        std::process::exit(0);
    }

    #[cfg(not(windows))]
    {
        update.install(bytes).map_err(|e| format!("Install failed: {e}"))?;
        app.restart();
    }
}

#[cfg_attr(not(windows), allow(dead_code))]
fn looks_like_pe(path: &Path) -> bool {
    let mut buf = [0u8; 2];
    std::fs::File::open(path)
        .and_then(|mut f| f.read_exact(&mut buf))
        .is_ok()
        && buf == *b"MZ"
}

#[cfg(windows)]
fn spawn_reinstaller(installer: &Path) -> Result<(), String> {
    let relaunch = std::env::current_exe().ok();
    let helper = match write_helper_exe() {
        Ok(p) => p,
        Err(e) => {
            append_update_log(&format!("native helper copy failed ({e}); using cmd"));
            return spawn_cmd_reinstaller(installer, relaunch.as_deref());
        }
    };

    let mut cmd = std::process::Command::new(&helper);
    cmd.arg("--apply-update")
        .arg("--installer")
        .arg(installer)
        .arg("--wait-pid")
        .arg(std::process::id().to_string());
    if let Some(exe) = relaunch.as_ref() {
        cmd.arg("--relaunch").arg(exe);
    }
    spawn_detached(&mut cmd)?;
    append_update_log(&format!(
        "spawned reinstaller {} for {}",
        helper.display(),
        installer.display()
    ));
    Ok(())
}

#[cfg(windows)]
fn write_helper_exe() -> Result<PathBuf, String> {
    let src = std::env::current_exe().map_err(|e| format!("Could not locate MaxSpeech: {e}"))?;
    let dest = std::env::temp_dir().join(format!(
        "MaxSpeech-reinstaller-{}.exe",
        std::process::id()
    ));
    std::fs::copy(&src, &dest).map_err(|e| format!("Could not prepare updater: {e}"))?;
    Ok(dest)
}

#[cfg(windows)]
fn spawn_cmd_reinstaller(installer: &Path, relaunch: Option<&Path>) -> Result<(), String> {
    let script = std::env::temp_dir().join(format!(
        "MaxSpeech-reinstaller-{}.cmd",
        std::process::id()
    ));
    let relaunch_s = relaunch
        .map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_default();
    let body = format!(
        "@echo off\r\n\
         setlocal EnableExtensions\r\n\
         set \"INSTALLER={}\"\r\n\
         set \"WAITPID={}\"\r\n\
         set \"RELAUNCH={}\"\r\n\
         set \"WEBSITE={}\"\r\n\
         :wait\r\n\
         tasklist /FI \"PID eq %WAITPID%\" | find \"%WAITPID%\" >nul\r\n\
         if not errorlevel 1 (\r\n\
           timeout /t 1 /nobreak >nul\r\n\
           goto wait\r\n\
         )\r\n\
         timeout /t 2 /nobreak >nul\r\n\
         taskkill /F /IM maxspeech.exe >nul 2>&1\r\n\
         timeout /t 2 /nobreak >nul\r\n\
         \"%INSTALLER%\" /P /UPDATE\r\n\
         if errorlevel 1 goto fail\r\n\
         timeout /t 3 /nobreak >nul\r\n\
         tasklist /FI \"IMAGENAME eq maxspeech.exe\" | find /I \"maxspeech.exe\" >nul\r\n\
         if errorlevel 1 (\r\n\
           if exist \"%RELAUNCH%\" start \"\" \"%RELAUNCH%\"\r\n\
         )\r\n\
         exit /b 0\r\n\
         :fail\r\n\
         start \"\" \"%WEBSITE%\"\r\n\
         mshta \"javascript:alert('{}\');close()\"\r\n\
         exit /b 1\r\n",
        installer.display(),
        std::process::id(),
        relaunch_s,
        WEBSITE_WINDOWS,
        UPDATE_FAILED_MESSAGE.replace('\'', ""),
    );
    std::fs::write(&script, body).map_err(|e| format!("Could not prepare updater: {e}"))?;
    let mut cmd = std::process::Command::new("cmd.exe");
    cmd.args(["/C", &script.to_string_lossy()]);
    spawn_detached(&mut cmd)
}

/// Breakaway fails with "Access is denied" when our job object forbids it
/// (seen in update.log 2026-12-09), so retry without it instead of giving up.
#[cfg(windows)]
fn spawn_detached(cmd: &mut std::process::Command) -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    const BASE: u32 = CREATE_NEW_PROCESS_GROUP | CREATE_NO_WINDOW;
    if let Err(e) = cmd.creation_flags(BASE | CREATE_BREAKAWAY_FROM_JOB).spawn() {
        append_update_log(&format!("spawn with job breakaway failed ({e}); retrying without"));
        cmd.creation_flags(BASE)
            .spawn()
            .map_err(|e| format!("Could not launch installer: {e}"))?;
    }
    Ok(())
}

#[cfg(windows)]
fn apply_update_helper(args: &[String]) -> Result<(), String> {
    let parsed = parse_helper_args(args)?;
    append_update_log(&format!(
        "reinstaller waiting for pid {:?} installer={}",
        parsed.wait_pid,
        parsed.installer.display()
    ));

    if let Some(pid) = parsed.wait_pid {
        let _ = wait_for_pid(pid, Duration::from_secs(90));
    }
    std::thread::sleep(Duration::from_secs(2));
    kill_running_maxspeech();
    std::thread::sleep(Duration::from_secs(2));

    if !parsed.installer.is_file() {
        return Err(format!(
            "installer missing: {}",
            parsed.installer.display()
        ));
    }
    if !looks_like_pe(&parsed.installer) {
        return Err("installer is not a Windows executable".into());
    }

    append_update_log(&format!(
        "running installer (passive) {}",
        parsed.installer.display()
    ));
    let status = std::process::Command::new(&parsed.installer)
        .args(["/P", "/UPDATE"])
        .status()
        .map_err(|e| format!("Could not launch installer: {e}"))?;
    append_update_log(&format!("installer exited {status}"));

    if !status.success() {
        return Err(format!("installer exited {status}"));
    }

    std::thread::sleep(Duration::from_secs(3));
    if !maxspeech_running() {
        if let Some(exe) = parsed.relaunch.as_ref().filter(|p| p.is_file()) {
            append_update_log(&format!("relaunching {}", exe.display()));
            let _ = open_path(exe);
        } else {
            for candidate in default_relaunch_paths() {
                if candidate.is_file() {
                    append_update_log(&format!("relaunching {}", candidate.display()));
                    let _ = open_path(&candidate);
                    break;
                }
            }
        }
    }
    Ok(())
}

#[cfg(not(windows))]
fn apply_update_helper(_args: &[String]) -> Result<(), String> {
    Err("reinstaller is Windows-only".into())
}

#[derive(Debug)]
struct HelperArgs {
    installer: PathBuf,
    wait_pid: Option<u32>,
    relaunch: Option<PathBuf>,
}

fn parse_helper_args(args: &[String]) -> Result<HelperArgs, String> {
    let mut installer = None;
    let mut wait_pid = None;
    let mut relaunch = None;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--installer" => {
                i += 1;
                installer = args.get(i).map(PathBuf::from);
            }
            "--wait-pid" => {
                i += 1;
                wait_pid = args.get(i).and_then(|s| s.parse().ok());
            }
            "--relaunch" => {
                i += 1;
                relaunch = args.get(i).map(PathBuf::from);
            }
            _ => {}
        }
        i += 1;
    }
    Ok(HelperArgs {
        installer: installer.ok_or_else(|| "missing --installer".to_string())?,
        wait_pid,
        relaunch,
    })
}

#[cfg(windows)]
fn wait_for_pid(pid: u32, timeout: Duration) -> bool {
    use windows::Win32::Foundation::{CloseHandle, WAIT_OBJECT_0};
    use windows::Win32::System::Threading::{
        OpenProcess, WaitForSingleObject, PROCESS_SYNCHRONIZE,
    };

    unsafe {
        let Ok(handle) = OpenProcess(PROCESS_SYNCHRONIZE, false, pid) else {
            return true;
        };
        let ms = timeout.as_millis().min(u32::MAX as u128) as u32;
        let result = WaitForSingleObject(handle, ms);
        let _ = CloseHandle(handle);
        result == WAIT_OBJECT_0
    }
}

#[cfg(windows)]
fn kill_running_maxspeech() {
    use std::os::windows::process::CommandExt;
    let _ = std::process::Command::new("taskkill")
        .args(["/F", "/IM", "maxspeech.exe"])
        .creation_flags(CREATE_NO_WINDOW)
        .output();
}

#[cfg(windows)]
fn maxspeech_running() -> bool {
    use std::os::windows::process::CommandExt;
    let out = std::process::Command::new("tasklist")
        .args(["/FI", "IMAGENAME eq maxspeech.exe", "/NH"])
        .creation_flags(CREATE_NO_WINDOW)
        .output();
    match out {
        Ok(o) => String::from_utf8_lossy(&o.stdout)
            .to_ascii_lowercase()
            .contains("maxspeech.exe"),
        Err(_) => false,
    }
}

#[cfg(windows)]
fn default_relaunch_paths() -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Some(local) = std::env::var_os("LOCALAPPDATA") {
        out.push(PathBuf::from(local).join("MaxSpeech").join("maxspeech.exe"));
    }
    if let Some(roaming) = std::env::var_os("APPDATA") {
        out.push(
            PathBuf::from(roaming)
                .join("MaxSpeech")
                .join("maxspeech.exe"),
        );
    }
    out
}

#[cfg(windows)]
fn open_path(path: &Path) -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    std::process::Command::new("cmd")
        .args(["/C", "start", "", &path.to_string_lossy()])
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .map_err(|e| e.to_string())?;
    Ok(())
}

fn open_website() -> Result<(), String> {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        std::process::Command::new("cmd")
            .args(["/C", "start", "", WEBSITE_WINDOWS])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map_err(|e| e.to_string())?;
        return Ok(());
    }
    #[cfg(not(windows))]
    {
        Ok(())
    }
}

fn show_update_failed_dialog() {
    crate::show_native_error("MaxSpeech update failed", UPDATE_FAILED_MESSAGE);
}

fn append_update_log(text: &str) {
    let dir = PathBuf::from(crate::store::data_dir()).join("logs");
    let _ = std::fs::create_dir_all(&dir);
    let path = dir.join("update.log");
    let stamp = chrono::Local::now().format("%Y-%m-%d %H:%M:%S");
    let line = format!("{stamp}  {text}\n");
    let _ = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)
        .and_then(|mut f| f.write_all(line.as_bytes()));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_helper_args_reads_installer_and_pid() {
        let args = vec![
            "MaxSpeech-reinstaller.exe".into(),
            "--apply-update".into(),
            "--installer".into(),
            "C:\\temp\\setup.exe".into(),
            "--wait-pid".into(),
            "4242".into(),
            "--relaunch".into(),
            "C:\\MaxSpeech\\maxspeech.exe".into(),
        ];
        let parsed = parse_helper_args(&args).unwrap();
        assert_eq!(parsed.installer, PathBuf::from("C:\\temp\\setup.exe"));
        assert_eq!(parsed.wait_pid, Some(4242));
        assert_eq!(
            parsed.relaunch.unwrap(),
            PathBuf::from("C:\\MaxSpeech\\maxspeech.exe")
        );
    }

    #[test]
    fn parse_helper_args_requires_installer() {
        let err = parse_helper_args(&["--apply-update".into()]).unwrap_err();
        assert!(err.contains("missing --installer"));
    }
}
