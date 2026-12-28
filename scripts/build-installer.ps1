# Fast MaxSpeech installer build - reserves headroom for rustc/lld (~8GB Node + parallel cargo).
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$env:CARGO_BUILD_JOBS = "8"
$env:CARGO_TERM_COLOR = "always"
# Vite/tsc + Tauri CLI get a large V8 heap so the frontend step doesn't thrash.
$env:NODE_OPTIONS = "--max-old-space-size=8192"

$conf = Get-Content (Join-Path $root "src-tauri\tauri.conf.json") -Raw | ConvertFrom-Json
$ver = $conf.version
Write-Host "Building MaxSpeech $ver installer (CARGO_BUILD_JOBS=$env:CARGO_BUILD_JOBS, NODE heap 8GB)..." -ForegroundColor Cyan
# Installed apps refuse an update without this signature. MSI is skipped: it rejects "-beta" versions.
$env:TAURI_SIGNING_PRIVATE_KEY = Get-Content (Join-Path $root "src-tauri\keys\maxspeech.key") -Raw
$env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD = ""
npx tauri build --ci --bundles nsis
$tauriExit = $LASTEXITCODE
$env:TAURI_SIGNING_PRIVATE_KEY = $null
if ($tauriExit -ne 0) { Write-Error "tauri build failed (exit=$tauriExit)" }

$nsis = Join-Path $root "src-tauri\target\release\bundle\nsis\MaxSpeech_${ver}_x64-setup.exe"
if (-not (Test-Path $nsis)) {
  Write-Error "Installer not found at $nsis (tauri exit=$tauriExit)"
}

Write-Host ""
Write-Host "Installer ready:" -ForegroundColor Green
Write-Host "  $nsis"
Write-Host "  size=$((Get-Item $nsis).Length) sha256=$((Get-FileHash -Algorithm SHA256 -Path $nsis).Hash.ToLowerInvariant())"
Write-Host ""
Write-Host "Next: upload it to maxspeech.maximus-dev.com (runbook: AGENTS.md of maxspeech-site)." -ForegroundColor Cyan
