import { useEffect, useRef, useState, type CSSProperties } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { enable, disable, isEnabled } from "@tauri-apps/plugin-autostart";
import Toggle from "../../components/Toggle";
import ConfirmModal from "../../components/ConfirmModal";
import {
  checkForUpdate,
  formatUpdateFailure,
  getAppVersion,
  installAvailableUpdate,
  openUpdateWebsite,
  UPDATE_FAILED_MESSAGE,
  type UpdateInfo,
} from "../../lib/updater";
import {
  maxTakeMinutes,
  tierSupportsMultilingual,
  type PlanStatus,
} from "../../lib/plan";
import {
  THEME_OPTIONS,
  normalizeTheme,
  persistTheme,
  type UiTheme,
} from "../../lib/theme";
import type { PageId } from "../Shell";
import { scheduleCloudSettingsPush } from "../../lib/cloudSync";
import {
  DEFAULT_STT_LANGUAGES,
  MAX_STT_LANGUAGES,
  STT_LANGUAGES,
  monolingualLanguages,
  parseSttLanguages,
} from "../../lib/sttLanguages";
import { FLAGS } from "../../lib/flags";
import { openUrl } from "@tauri-apps/plugin-opener";
import { defaultHotkey, detectOs, formatHotkey } from "../../lib/platform";

const ALL_PRESET_KEYS = [
  "ctrl+super", // Ctrl + Win — Windows LL hook only
  "ctrl+space",
  "alt+space",
  "ctrl+shift+space",
  "ctrl+shift+z",
  "ctrl+`",
  "f8",
  "f9",
  "ctrl+shift+d",
];

const PRESET_KEYS =
  detectOs() === "windows"
    ? ALL_PRESET_KEYS
    : ALL_PRESET_KEYS.filter((k) => k !== "ctrl+super");

export default function SettingsPage({
  onChanged,
  onUpdateFound,
  onNavigate,
  onEnterSelectDelete,
}: {
  onChanged: () => void;
  onUpdateFound?: (info: UpdateInfo | null) => void;
  onNavigate?: (p: PageId) => void;
  onEnterSelectDelete?: () => void;
}) {
  const [autostart, setAutostart] = useState(false);
  const [openOnLaunch, setOpenOnLaunch] = useState(false);
  const [showLive, setShowLive] = useState(true);
  const [aiEnhance, setAiEnhance] = useState(true);
  const [cleanupLevel, setCleanupLevel] = useState<"light" | "medium" | "high">("medium");
  const [soundCue, setSoundCue] = useState(false);
  const [soundCueVolume, setSoundCueVolume] = useState(60);
  const [soundFollowSystem, setSoundFollowSystem] = useState(true);
  const [insertSpace, setInsertSpace] = useState(true);
  const [restoreClipboard, setRestoreClipboard] = useState(false);
  const [mouseHotkey, setMouseHotkey] = useState("");
  const [hotkey, setHotkey] = useState(defaultHotkey());
  const [hotkeyMode, setHotkeyMode] = useState<"hold" | "toggle">("hold");
  const [capturing, setCapturing] = useState(false);
  const [hotkeyMsg, setHotkeyMsg] = useState("");
  const captureRef = useRef<HTMLButtonElement>(null);
  const [appVersion, setAppVersion] = useState("…");
  const [updateInfo, setUpdateInfo] = useState<UpdateInfo | null>(null);
  const [checkingUpdate, setCheckingUpdate] = useState(false);
  const [updating, setUpdating] = useState(false);
  const [updatePct, setUpdatePct] = useState<number | null>(null);
  const [updateMsg, setUpdateMsg] = useState("");
  const [plan, setPlan] = useState<PlanStatus | null>(null);
  const [uiTheme, setUiTheme] = useState<UiTheme>("dark");
  const [sttMultilingual, setSttMultilingual] = useState(false);
  const [sttLanguages, setSttLanguages] = useState<string[]>([...DEFAULT_STT_LANGUAGES]);
  const [langQuery, setLangQuery] = useState("");
  const shownLanguages = STT_LANGUAGES.filter((l) => l.label.toLowerCase().includes(langQuery.trim().toLowerCase()));
  const [micDevices, setMicDevices] = useState<{ name: string; is_default: boolean }[]>([]);
  const [micDevice, setMicDevice] = useState("default");
  const [micMsg, setMicMsg] = useState("");
  const [micTesting, setMicTesting] = useState(false);
  const [micLevel, setMicLevel] = useState(0);

  useEffect(() => {
    refresh();
    // Mic list must not depend on the rest of settings loading — a failed
    // get_setting earlier used to skip microphones entirely.
    void loadMicrophones();
    isEnabled().then(setAutostart).catch(() => {});
    getAppVersion().then(setAppVersion).catch(() => setAppVersion("0.1.0"));
    const onPlan = () => {
      void invoke<PlanStatus>("get_plan_status").then(setPlan).catch(() => {});
    };
    window.addEventListener("maxspeech-plan-changed", onPlan);
    return () => window.removeEventListener("maxspeech-plan-changed", onPlan);
  }, []);

  useEffect(() => {
    if (!micTesting) {
      setMicLevel(0);
      return;
    }
    let unlisten: (() => void) | undefined;
    void listen<number>("mic-test-level", (e) => {
      setMicLevel(typeof e.payload === "number" ? e.payload : 0);
    }).then((fn) => {
      unlisten = fn;
    });
    return () => {
      unlisten?.();
    };
  }, [micTesting]);

  useEffect(() => {
    if (!capturing) return;
    const onKey = async (e: KeyboardEvent) => {
      e.preventDefault();
      e.stopPropagation();
      if (e.key === "Escape") {
        setCapturing(false);
        return;
      }
      const k = e.key.toLowerCase();
      const parts: string[] = [];
      if (e.ctrlKey) parts.push("ctrl");
      if (e.altKey) parts.push("alt");
      if (e.shiftKey) parts.push("shift");
      if (e.metaKey) parts.push("super");

      // Modifier-only (e.g. Ctrl+Win): accept when 2+ modifiers are held.
      // Ctrl+Alt alone is intentionally blocked.
      if (["control", "shift", "alt", "meta"].includes(k)) {
        if (parts.length < 2) return;
        const combo = parts.join("+");
        if (combo === "ctrl+alt" || combo === "alt+ctrl") return;
        setCapturing(false);
        try {
          await invoke("set_hotkey", { shortcut: combo });
          setHotkey(combo);
          setHotkeyMsg(`Hotkey set to ${formatHotkey(combo)}`);
          scheduleCloudSettingsPush();
          onChanged();
        } catch (err) {
          setHotkeyMsg(`Could not set hotkey: ${err}`);
        }
        return;
      }

      let key = k;
      if (key === " ") key = "space";
      if (key.startsWith("arrow")) key = key.replace("arrow", "");
      if (
        key.length === 1 ||
        key.startsWith("f") ||
        ["space", "tab", "enter", "backspace"].includes(key)
      ) {
        parts.push(key);
      } else {
        return;
      }

      const combo = parts.join("+");
      setCapturing(false);
      try {
        await invoke("set_hotkey", { shortcut: combo });
        setHotkey(combo);
        setHotkeyMsg(`Hotkey set to ${formatHotkey(combo)}`);
        scheduleCloudSettingsPush();
        onChanged();
      } catch (err) {
        setHotkeyMsg(`Could not set hotkey: ${err}`);
      }
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [capturing, onChanged]);

  async function refresh() {
    try {
      const openLaunch = await invoke<string>("get_setting", {
        key: "open_window_on_launch",
      });
      // Default off: stay in tray at PC login unless the user opts in.
      setOpenOnLaunch(openLaunch === "true");
      const live = await invoke<string>("get_setting", { key: "show_live_transcript" });
      setShowLive(live !== "false");
      const enhance = await invoke<string>("get_setting", { key: "ai_enhance" });
      setAiEnhance(enhance !== "false");
      const level = await invoke<string>("get_setting", { key: "cleanup_level" });
      setCleanupLevel(level === "light" || level === "high" ? level : "medium");
      const sound = await invoke<string>("get_setting", { key: "sound_cue" });
      setSoundCue(sound === "true");
      const soundVol = await invoke<string>("get_setting", { key: "sound_cue_volume" });
      setSoundCueVolume(cueVolumePercent(soundVol));
      const follow = await invoke<string>("get_setting", { key: "sound_cue_follow_system" });
      setSoundFollowSystem(follow !== "false");
      const space = await invoke<string>("get_setting", { key: "trailing_space" });
      setInsertSpace(space !== "false");
      const restore = await invoke<string>("get_setting", { key: "restore_clipboard" });
      setRestoreClipboard(restore === "true");
      setMouseHotkey((await invoke<string | null>("get_setting", { key: "mouse_hotkey" })) ?? "");
      const theme = await invoke<string>("get_setting", { key: "ui_theme" });
      setUiTheme(normalizeTheme(theme));
      setHotkey(await invoke<string>("get_hotkey"));
      const mode = await invoke<string>("get_hotkey_mode");
      setHotkeyMode(mode === "toggle" ? "toggle" : "hold");
      let planStatus: PlanStatus | null = null;
      try {
        planStatus = await invoke<PlanStatus>("get_plan_status");
        setPlan(planStatus);
      } catch {
        // Backend may not be ready yet during parallel work
      }
      const multiAllowed = tierSupportsMultilingual(planStatus?.tier);
      const multi = await invoke<string>("get_setting", { key: "stt_multilingual" });
      let langs = parseSttLanguages(
        await invoke<string>("get_setting", { key: "stt_languages" }),
      );
      // Free tier: force single-language mode even if old settings said otherwise.
      // Prefer English when collapsing a stale multi-select (avoids language=ru on English speech).
      if (!multiAllowed) {
        if (multi === "true") {
          await invoke("set_setting", { key: "stt_multilingual", value: "false" });
        }
        const healed = monolingualLanguages(langs);
        if (multi === "true" || healed.join() !== langs.join()) {
          langs = healed;
          await invoke("set_setting", {
            key: "stt_languages",
            value: JSON.stringify(langs),
          });
        }
        setSttMultilingual(false);
      } else if (multi !== "true" && langs.length > 1) {
        langs = monolingualLanguages(langs);
        await invoke("set_setting", {
          key: "stt_languages",
          value: JSON.stringify(langs),
        });
        setSttMultilingual(false);
      } else {
        setSttMultilingual(multi === "true");
      }
      setSttLanguages(langs);
    } catch {
      // ignore — mic list loads on its own
    }
  }

  function micNamesMatch(a: string, b: string) {
    const norm = (s: string) =>
      s
        .toLowerCase()
        .replace(/[®™©]/g, " ")
        .replace(/\s+/g, " ")
        .trim();
    return a === b || norm(a) === norm(b);
  }

  async function loadMicrophones() {
    try {
      const devices = await invoke<{ name: string; is_default: boolean }[]>(
        "list_microphones",
      );
      setMicDevices(devices);
      const saved = await invoke<string>("get_microphone");
      if (!saved || saved === "default") {
        setMicDevice("default");
        return devices;
      }
      const match = devices.find((d) => micNamesMatch(d.name, saved));
      if (match) {
        setMicDevice(match.name);
        if (match.name !== saved) {
          // Heal stored name to the live device string (trademark glyphs, etc.).
          await invoke("set_microphone", { device: match.name });
        }
      } else {
        // Keep preference selected in UI if possible; don't silently wipe it.
        setMicDevice(saved);
        setMicMsg(
          `Saved mic “${saved}” isn’t connected right now — using system default until it’s back.`,
        );
      }
      return devices;
    } catch (e) {
      setMicDevices([]);
      setMicDevice("default");
      setMicMsg(`Could not list microphones: ${e}`);
      return [];
    }
  }

  async function applyMicrophone(device: string) {
    const next = device || "default";
    setMicDevice(next);
    setMicMsg("");
    try {
      const saved = await invoke<string>("set_microphone", { device: next });
      setMicDevice(saved || next);
      scheduleCloudSettingsPush();
      const label =
        (saved || next) === "default"
          ? "System default"
          : micDevices.find((d) => micNamesMatch(d.name, saved || next))?.name ||
            saved ||
            next;
      setMicMsg(`Saved — using ${label}`);
    } catch (e) {
      setMicMsg(`Could not set microphone: ${e}`);
      try {
        setMicDevice(await invoke<string>("get_microphone"));
      } catch {
        setMicDevice("default");
      }
    }
  }

  async function testSelectedMic() {
    setMicTesting(true);
    setMicMsg("Listening… speak now");
    setMicLevel(0);
    try {
      await loadMicrophones();
      const result = await invoke<{
        name: string;
        peak: number;
        ok: boolean;
        message: string;
      }>("test_microphone");
      setMicMsg(result.message || (result.ok ? `Hearing you on ${result.name}` : "No signal"));
    } catch (e) {
      setMicMsg(`Mic test failed: ${e}`);
    } finally {
      setMicTesting(false);
    }
  }

  async function toggleAutostart() {
    if (autostart) {
      await disable();
      setAutostart(false);
      await invoke("set_setting", { key: "launch_at_startup", value: "false" });
      scheduleCloudSettingsPush();
    } else {
      await enable();
      setAutostart(true);
      await invoke("set_setting", { key: "launch_at_startup", value: "true" });
      scheduleCloudSettingsPush();
    }
  }

  function saveCueVolume(value: number) {
    void invoke("set_setting", { key: "sound_cue_volume", value: String(value) }).then(() => {
      scheduleCloudSettingsPush();
      void invoke("preview_sound_cue", { volume: String(value) });
    });
  }

  async function applyMouseHotkey(value: string) {
    setMouseHotkey(value);
    await invoke("set_setting", { key: "mouse_hotkey", value });
  }

  async function toggleBool(
    key: string,
    current: boolean,
    setter: (v: boolean) => void,
  ) {
    const next = !current;
    setter(next);
    await invoke("set_setting", { key, value: next ? "true" : "false" });
    scheduleCloudSettingsPush();
  }

  async function toggleMultilingual() {
    if (!tierSupportsMultilingual(plan?.tier)) return;
    const next = !sttMultilingual;
    setSttMultilingual(next);
    try {
      await invoke("set_setting", {
        key: "stt_multilingual",
        value: next ? "true" : "false",
      });
    } catch (e) {
      setSttMultilingual(false);
      console.error(e);
      return;
    }
    // Single-language mode: prefer English if it was in the multi list.
    if (!next && sttLanguages.length > 1) {
      const one = monolingualLanguages(sttLanguages);
      setSttLanguages(one);
      await invoke("set_setting", {
        key: "stt_languages",
        value: JSON.stringify(one),
      });
    }
    scheduleCloudSettingsPush();
  }

  async function toggleSttLanguage(code: string) {
    const multiOn = sttMultilingual && tierSupportsMultilingual(plan?.tier);
    let next: string[];
    if (sttLanguages.includes(code)) {
      next = sttLanguages.filter((c) => c !== code);
      if (next.length === 0) next = ["en"];
    } else if (!multiOn) {
      next = [code];
    } else if (sttLanguages.length >= MAX_STT_LANGUAGES) {
      return;
    } else {
      next = [...sttLanguages, code];
    }
    setSttLanguages(next);
    await invoke("set_setting", {
      key: "stt_languages",
      value: JSON.stringify(next),
    });
    scheduleCloudSettingsPush();
  }

  async function applyMode(mode: "hold" | "toggle") {
    setHotkeyMode(mode);
    await invoke("set_hotkey_mode", { mode });
    scheduleCloudSettingsPush();
    onChanged();
  }

  async function applyThemeChoice(theme: UiTheme) {
    setUiTheme(theme);
    await persistTheme(theme);
    scheduleCloudSettingsPush();
  }

  async function applyPreset(combo: string) {
    try {
      await invoke("set_hotkey", { shortcut: combo });
      setHotkey(combo);
      setHotkeyMsg(`Hotkey set to ${formatHotkey(combo)}`);
      scheduleCloudSettingsPush();
      onChanged();
    } catch (err) {
      setHotkeyMsg(`Could not set hotkey: ${err}`);
    }
  }

  async function runUpdateCheck() {
    setCheckingUpdate(true);
    setUpdateMsg("");
    try {
      const info = await checkForUpdate();
      setUpdateInfo(info);
      onUpdateFound?.(info);
      setUpdateMsg(info ? `Version ${info.version} is available.` : "You're on the latest version.");
    } catch {
      setUpdateMsg("Couldn't check for updates right now.");
    } finally {
      setCheckingUpdate(false);
    }
  }

  async function applyUpdate() {
    if (updating) return;
    setUpdating(true);
    setUpdatePct(0);
    setUpdateMsg("Checking for the latest version…");
    try {
      await installAvailableUpdate((pct) => {
        setUpdatePct(pct);
        setUpdateMsg(
          pct != null && pct >= 100
            ? "Restarting…"
            : pct != null
              ? `Downloading update… ${pct}%`
              : "Downloading update…",
        );
      });
      setUpdateMsg("Restarting…");
    } catch (e) {
      const msg = formatUpdateFailure(e);
      if (msg.includes("latest version")) {
        setUpdateInfo(null);
        onUpdateFound?.(null);
        setUpdateMsg(msg);
      } else {
        setUpdateMsg(msg || UPDATE_FAILED_MESSAGE);
      }
      setUpdating(false);
      setUpdatePct(null);
    }
  }

  function enterSelectDelete() {
    onEnterSelectDelete?.();
    onNavigate?.("home");
  }

  return (
    <div className="page-shell space-y-7">
      <header>
        <h1 className="page-title">Settings</h1>
        <p className="page-subtitle">
          Preferences sync to your MaxSpeech cloud. Home history stays on this PC unless you&apos;re on Max.
        </p>
      </header>

      {/* Hotkey */}
      <section className="space-y-2.5">
        <h2 className="settings-section-title">Hotkey</h2>
        <div className="settings-group">
          <div className="settings-row">
            <div className="settings-row-text">
              <div className="settings-row-title">Dictation shortcut</div>
              <div className="settings-row-desc">
                Current:{" "}
                <span className="text-[var(--ms-turquoise)] font-medium">
                  {formatHotkey(hotkey)}
                </span>
              </div>
            </div>
            <button
              ref={captureRef}
              onClick={() => {
                setHotkeyMsg("");
                setCapturing(true);
              }}
              className={`px-3.5 py-1.5 text-xs rounded-full font-semibold shrink-0 transition-all ${
                capturing
                  ? "bg-[var(--ms-orange)] text-black animate-pulse"
                  : "btn-primary"
              }`}
            >
              {capturing ? "Press keys…" : "Change"}
            </button>
          </div>

          <div className="px-4 pb-4 pt-1">
            <div className="flex flex-wrap gap-1.5">
              {PRESET_KEYS.map((p) => (
                <button
                  key={p}
                  onClick={() => applyPreset(p)}
                  className={`text-[11px] px-2.5 py-1 rounded-full transition-colors ${
                    hotkey === p
                      ? "bg-[var(--ms-turquoise-glow)] text-[var(--ms-turquoise)]"
                      : "text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)]"
                  }`}
                  style={hotkey === p ? undefined : { background: "var(--ms-fill-muted)" }}
                >
                  {formatHotkey(p)}
                </button>
              ))}
            </div>
            {hotkeyMsg && (
              <p className="text-xs text-[var(--ms-turquoise)] mt-2">{hotkeyMsg}</p>
            )}
          </div>
        </div>

        <div className="settings-group p-3">
          <div className="text-xs text-[var(--ms-text-dim)] mb-2 px-1">Activation</div>
          <div className="grid grid-cols-2 gap-2">
            <ModeBtn
              active={hotkeyMode === "hold"}
              title="Press & hold"
              desc="Hold to talk, release to finish. Double-tap for hands-free, Esc cancels"
              onClick={() => applyMode("hold")}
            />
            <ModeBtn
              active={hotkeyMode === "toggle"}
              title="Press only"
              desc="Tap start, tap again to stop"
              onClick={() => applyMode("toggle")}
            />
          </div>
          <div className="text-xs text-[var(--ms-text-dim)] mt-3 mb-2 px-1">
            Mouse button (works like the hotkey)
          </div>
          <div className="grid grid-cols-4 gap-2">
            {(
              [
                ["", "Off"],
                ["middle", "Middle"],
                ["x1", "Side 4"],
                ["x2", "Side 5"],
              ] as const
            ).map(([value, label]) => (
              <button
                key={value || "off"}
                type="button"
                onClick={() => void applyMouseHotkey(value)}
                className={`min-h-[44px] rounded-xl text-sm transition-colors ${
                  mouseHotkey === value
                    ? "bg-[var(--ms-turquoise)]/15 text-[var(--ms-turquoise)]"
                    : "bg-[var(--ms-surface)] text-[var(--ms-text-soft)] hover:text-[var(--ms-text)]"
                }`}
              >
                {label}
              </button>
            ))}
          </div>
        </div>
      </section>

      {/* Microphone */}
      <section className="space-y-2.5">
        <h2 className="settings-section-title" style={{ color: "var(--ms-orange)" }}>
          Microphone
        </h2>
        <div className="settings-group">
          <div className="settings-row settings-row-stack">
            <div className="settings-row-text">
              <div className="settings-row-title">Input device</div>
              <div className="settings-row-desc">
                Defaults to your system microphone. Tap a device to save it — used for every
                dictation.
              </div>
            </div>
            <div className="mic-device-list" role="listbox" aria-label="Microphone input device">
              <button
                type="button"
                role="option"
                aria-selected={micDevice === "default"}
                className={`mic-device-option${micDevice === "default" ? " is-active" : ""}`}
                onClick={() => void applyMicrophone("default")}
              >
                <span className="mic-device-name">System default</span>
                {micDevices.find((d) => d.is_default) ? (
                  <span className="mic-device-meta">
                    {micDevices.find((d) => d.is_default)!.name}
                  </span>
                ) : null}
              </button>
              {micDevices.map((d) => {
                const active =
                  micDevice !== "default" && micNamesMatch(micDevice, d.name);
                return (
                  <button
                    key={d.name}
                    type="button"
                    role="option"
                    aria-selected={active}
                    className={`mic-device-option${active ? " is-active" : ""}`}
                    onClick={() => void applyMicrophone(d.name)}
                  >
                    <span className="mic-device-name">{d.name}</span>
                    {d.is_default ? (
                      <span className="mic-device-meta">System default</span>
                    ) : null}
                  </button>
                );
              })}
              {micDevices.length === 0 ? (
                <p className="text-xs text-[var(--ms-text-dim)] px-1 py-1">
                  No microphones found yet. Click Refresh or Test mic.
                </p>
              ) : null}
            </div>
            <div className="flex flex-wrap gap-2 mt-1 items-center">
              <button
                type="button"
                onClick={() =>
                  void loadMicrophones().then(() => setMicMsg("Microphone list refreshed"))
                }
                className="text-[11px] px-2.5 py-1.5 rounded-full text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors"
                style={{ background: "var(--ms-fill-muted)" }}
              >
                Refresh list
              </button>
              <button
                type="button"
                onClick={() => void testSelectedMic()}
                disabled={micTesting}
                className="btn-primary px-3 py-1.5 text-[11px] disabled:opacity-50"
              >
                {micTesting ? "Listening…" : "Test mic"}
              </button>
              {(micTesting || micLevel > 0) && (
                <div
                  className="mic-level-track"
                  title="Live input level"
                  aria-hidden
                >
                  <div
                    className="mic-level-fill"
                    style={{ width: `${Math.round(micLevel * 100)}%` }}
                  />
                </div>
              )}
            </div>
            {micMsg ? (
              <p
                className={`text-xs mt-1 ${
                  micMsg.toLowerCase().includes("fail") ||
                  micMsg.toLowerCase().includes("could not") ||
                  micMsg.toLowerCase().includes("silence")
                    ? "text-[var(--ms-error)]"
                    : "text-[var(--ms-turquoise)]"
                }`}
              >
                {micMsg}
              </p>
            ) : null}
          </div>
        </div>
      </section>

      {/* Dictation toggles */}
      <section className="space-y-2.5">
        <h2 className="settings-section-title" style={{ color: "var(--ms-orange)" }}>
          Dictation
        </h2>
        <div className="settings-group">
          <SettingsToggle
            title="Show live transcript"
            desc="Show words on the bottom bar while speaking"
            checked={showLive}
            onChange={() => toggleBool("show_live_transcript", showLive, setShowLive)}
          />
          <div className="settings-row">
            <div className="settings-row-text">
              <div className="settings-row-title">AI enhance</div>
              <div className="settings-row-desc">
                {!aiEnhance
                  ? "Keep your words; clean punctuation, hesitations, and clear corrections."
                  : cleanupLevel === "light"
                    ? "Light: fixes misheard words, ums and punctuation. Never rewords."
                    : cleanupLevel === "high"
                      ? "High: also smooths phrasing and grammar into clean writing."
                      : "Fixes misheard words, filler, capitals and lists using the surrounding app."}
              </div>
            </div>
            <div className="flex items-center gap-2 shrink-0">
              {aiEnhance ? (
                <div
                  className="seg"
                  role="radiogroup"
                  aria-label="AI enhance strength"
                  style={{ "--seg-i": Math.max(0, CLEANUP_LEVELS.findIndex(([v]) => v === cleanupLevel)), "--seg-n": CLEANUP_LEVELS.length } as CSSProperties}
                >
                  <span className="seg-thumb" aria-hidden />
                  {CLEANUP_LEVELS.map(([value, label]) => (
                    <button
                      key={value}
                      type="button"
                      role="radio"
                      aria-checked={cleanupLevel === value}
                      className={`seg-opt${cleanupLevel === value ? " is-active" : ""}`}
                      onClick={() => {
                        setCleanupLevel(value);
                        void invoke("set_setting", { key: "cleanup_level", value }).then(() =>
                          scheduleCloudSettingsPush(),
                        );
                      }}
                    >
                      {label}
                    </button>
                  ))}
                </div>
              ) : null}
              <Toggle
                checked={aiEnhance}
                onChange={() => toggleBool("ai_enhance", aiEnhance, setAiEnhance)}
                label="AI enhance"
              />
            </div>
          </div>
          <SettingsToggle
            title="Trailing space"
            desc="Add a space after each insertion so you can keep typing"
            checked={insertSpace}
            onChange={() => toggleBool("trailing_space", insertSpace, setInsertSpace)}
          />
          <SettingsToggle
            title="Restore clipboard after paste"
            desc="Put back what you had copied about 1.5 s after each dictation. Leave off if a chat app ever pastes your old clipboard."
            checked={restoreClipboard}
            onChange={() =>
              toggleBool("restore_clipboard", restoreClipboard, setRestoreClipboard)
            }
          />
          <div className="settings-row">
            <div className="settings-row-text">
              <div className="settings-row-title">Start / stop sound</div>
              <div className="settings-row-desc">
                Custom liquid-glass chime when dictation starts and stops
              </div>
            </div>
            <div className="flex items-center gap-2 shrink-0">
              {soundCue ? (
                <input
                  type="range"
                  className="sound-vol-slider"
                  min={0}
                  max={100}
                  step={5}
                  value={soundCueVolume}
                  aria-label="Sound cue volume"
                  title={`${soundCueVolume}%`}
                  onChange={(e) => setSoundCueVolume(Number(e.currentTarget.value))}
                  onPointerUp={(e) => saveCueVolume(Number(e.currentTarget.value))}
                  onKeyUp={(e) => saveCueVolume(Number(e.currentTarget.value))}
                />
              ) : null}
              <Toggle
                checked={soundCue}
                onChange={() => {
                  const next = !soundCue;
                  setSoundCue(next);
                  void invoke("set_setting", {
                    key: "sound_cue",
                    value: next ? "true" : "false",
                  }).then(() => {
                    scheduleCloudSettingsPush();
                    if (next) {
                      void invoke("preview_sound_cue", {
                        volume: String(soundCueVolume),
                      });
                    }
                  });
                }}
                label="Start / stop sound"
              />
            </div>
          </div>
          {soundCue ? (
            <SettingsToggle
              title="Quieter when PC volume is high"
              desc="The louder your PC is turned up, the softer the chime plays"
              checked={soundFollowSystem}
              onChange={() => {
                const next = !soundFollowSystem;
                setSoundFollowSystem(next);
                void invoke("set_setting", {
                  key: "sound_cue_follow_system",
                  value: next ? "true" : "false",
                }).then(() => {
                  scheduleCloudSettingsPush();
                  void invoke("preview_sound_cue", { volume: String(soundCueVolume) });
                });
              }}
            />
          ) : null}
          <SettingsToggle
            title="Multilingual"
            desc={
              tierSupportsMultilingual(plan?.tier)
                ? "Code-switch between languages in one dictation (pick up to 5). Off = one language."
                : "Pro and Max only. Free plan can use one language at a time."
            }
            checked={sttMultilingual && tierSupportsMultilingual(plan?.tier)}
            onChange={() => void toggleMultilingual()}
            disabled={!tierSupportsMultilingual(plan?.tier)}
          />
          <div className="settings-row settings-row-stack">
            <div className="settings-row-text">
              <div className="settings-row-title">
                {sttMultilingual && tierSupportsMultilingual(plan?.tier)
                  ? "Languages (up to 5)"
                  : "Language"}
              </div>
              <div className="settings-row-desc">
                {sttMultilingual && tierSupportsMultilingual(plan?.tier)
                  ? "Code-switch mid-sentence between supported languages. For clearest English-only dictation, turn Multilingual off and select English."
                  : "Speech recognition language for live dictation. Free plan: one language."}
              </div>
            </div>
            {sttMultilingual && tierSupportsMultilingual(plan?.tier) ? (
              <div className="lang-count">
                {sttLanguages.length} of {MAX_STT_LANGUAGES} selected
              </div>
            ) : null}
            <input
              type="search"
              className="input-field lang-search w-full px-3 py-2.5 text-sm"
              value={langQuery}
              onChange={(e) => setLangQuery(e.target.value)}
              placeholder="Search languages…"
              aria-label="Search languages"
            />
            {shownLanguages.length === 0 ? <div className="lang-count">No language matches</div> : null}
            <div className="lang-grid">
              {shownLanguages.map((lang) => {
                const multiOn =
                  sttMultilingual && tierSupportsMultilingual(plan?.tier);
                const active = sttLanguages.includes(lang.code);
                const lockedOut =
                  multiOn && !active && sttLanguages.length >= MAX_STT_LANGUAGES;
                return (
                  <button
                    key={lang.code}
                    type="button"
                    role={multiOn ? "checkbox" : "radio"}
                    aria-checked={active}
                    className={`lang-opt${active ? " is-active" : ""}`}
                    disabled={lockedOut}
                    onClick={() => void toggleSttLanguage(lang.code)}
                  >
                    <img className="lang-flag" src={FLAGS[lang.code]} alt="" width="22" height="15" draggable={false} />
                    <span className="lang-opt-label">{lang.label}</span>
                    <span className="lang-opt-check" aria-hidden>
                      <svg viewBox="0 0 16 16" width="10" height="10">
                        <path d="M3.5 8.5l3 3 6-7" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
                      </svg>
                    </span>
                  </button>
                );
              })}
            </div>
          </div>
          <div className="settings-row">
            <div className="settings-row-text">
              <div className="settings-row-title">Max recording</div>
              <div className="settings-row-desc">
                Per recording on your plan. Fast Speech: 5 minutes.
              </div>
            </div>
            <span className="text-sm text-[var(--ms-turquoise)] font-medium shrink-0">
              {maxTakeMinutes(plan?.tier)} min
            </span>
          </div>
        </div>
      </section>

      {/* Phase 2: shown once the local engines are wired. */}
      <LocalModelSection />

      {/* Theme */}
      <section className="space-y-2.5">
        <h2 className="settings-section-title">Theme</h2>
        <div className="settings-group p-3">
          <div className="grid grid-cols-3 gap-3">
            {THEME_OPTIONS.map((opt) => (
              <ThemeCard
                key={opt.id}
                theme={opt.id}
                active={uiTheme === opt.id}
                title={opt.label}
                desc={opt.desc}
                onClick={() => applyThemeChoice(opt.id)}
              />
            ))}
          </div>
        </div>
      </section>

      {/* General */}
      <section className="space-y-2.5">
        <h2 className="settings-section-title" style={{ color: "var(--ms-orange)" }}>
          General
        </h2>
        <div className="settings-group">
          <SettingsToggle
            title="Launch at startup"
            desc="Start MaxSpeech in the background when you log in"
            checked={autostart}
            onChange={toggleAutostart}
          />
          {autostart && (
            <div className="settings-nested">
              <SettingsToggle
                title="Show window at login"
                desc="Off keeps MaxSpeech in the tray until you open it"
                checked={openOnLaunch}
                onChange={() =>
                  toggleBool(
                    "open_window_on_launch",
                    openOnLaunch,
                    setOpenOnLaunch,
                  )
                }
              />
            </div>
          )}
        </div>
      </section>

      {/* About */}
      <section className="space-y-2.5 pb-4">
        <h2 className="settings-section-title">About &amp; updates</h2>
        <div className="settings-group">
          <div className="settings-row">
            <div className="settings-row-text">
              <div className="settings-row-title">MaxSpeech</div>
              <div className="settings-row-desc">
                Version{" "}
                <span className="text-[var(--ms-turquoise)]">{appVersion}</span>
              </div>
            </div>
            <button
              onClick={runUpdateCheck}
              disabled={checkingUpdate || updating}
              className={`update-check-btn${checkingUpdate ? " is-busy" : ""}`}
              aria-busy={checkingUpdate}
            >
              {checkingUpdate ? <span className="ms-spinner" aria-hidden /> : null}
              {checkingUpdate ? "Checking" : "Check"}
            </button>
          </div>
          {checkingUpdate ? <div className="update-scan" aria-hidden /> : null}

          {updateInfo && (
            <div className="mx-3 mb-3 rounded-2xl bg-[var(--ms-turquoise-glow)] p-3 space-y-3">
              <div className="text-sm font-medium text-[var(--ms-turquoise)]">
                Update available — v{updateInfo.version}
              </div>
              {updateInfo.body && (
                <p className="text-xs text-[var(--ms-text-soft)] whitespace-pre-wrap">
                  {updateInfo.body}
                </p>
              )}
              <button
                onClick={applyUpdate}
                disabled={updating}
                className="btn-primary px-4 py-2 text-xs inline-flex items-center gap-2"
              >
                {updating ? <span className="ms-spinner" aria-hidden /> : null}
                {updating
                  ? updatePct != null && updatePct >= 100
                    ? "Restarting…"
                    : updatePct != null
                      ? `Installing ${updatePct}%…`
                      : "Restarting…"
                  : "Update now"}
              </button>
            </div>
          )}

          {updateMsg && (
            <div className="px-4 pb-3 space-y-2">
              <p
                className={`text-xs leading-relaxed ${
                  updateMsg.toLowerCase().includes("fail") ||
                  updateMsg.toLowerCase().includes("couldn't") ||
                  updateMsg.toLowerCase().includes("could not")
                    ? "text-[var(--ms-error)]"
                    : "text-[var(--ms-text-dim)]"
                }`}
              >
                {updateMsg}
              </p>
              {(updateMsg.toLowerCase().includes("fail") ||
                updateMsg.toLowerCase().includes("website")) && (
                <button
                  type="button"
                  onClick={() => void openUpdateWebsite()}
                  className="px-3 py-1.5 text-xs rounded-full font-semibold text-[var(--ms-turquoise)] hover:text-[var(--ms-hover-fg)] transition-colors"
                  style={{ background: "var(--ms-fill-muted)" }}
                >
                  Open website
                </button>
              )}
            </div>
          )}

          <div className="settings-row">
            <div className="settings-row-text">
              <div className="settings-row-title">Legal</div>
              <div className="settings-row-desc">
                Terms of Service and Privacy Policy
              </div>
            </div>
            <div className="flex gap-2 shrink-0">
              <button
                type="button"
                className="px-3 py-1.5 text-xs rounded-full text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors"
                style={{ background: "var(--ms-fill-muted)" }}
                onClick={() =>
                  void openUrl("https://maxspeech.vercel.app/terms.html")
                }
              >
                Terms
              </button>
              <button
                type="button"
                className="px-3 py-1.5 text-xs rounded-full text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors"
                style={{ background: "var(--ms-fill-muted)" }}
                onClick={() =>
                  void openUrl("https://maxspeech.vercel.app/privacy.html")
                }
              >
                Privacy
              </button>
            </div>
          </div>
          <p className="px-4 pb-3 text-[11px] text-[var(--ms-text-dim)] leading-relaxed">
            Remake keeps at most 10 recent recordings on this PC. Live dictation
            uses speech/AI APIs; MaxSpeech does not train models on your content.
          </p>
        </div>
      </section>

      {/* Danger zone */}
      <section className="space-y-2.5 pb-6">
        <h2 className="settings-section-title" style={{ color: "var(--ms-error)" }}>
          Danger zone
        </h2>
        <div className="danger-zone">
          <div className="p-4 space-y-3">
            <div>
              <div className="text-sm font-medium text-[var(--ms-text)]">Delete history</div>
              <p className="text-[11px] text-[var(--ms-text-dim)] mt-1 leading-relaxed">
                Pick transcriptions on Home and delete them in bulk.
              </p>
            </div>
            <button
              type="button"
              onClick={enterSelectDelete}
              className="w-full px-4 py-2.5 text-xs font-semibold rounded-full transition-colors text-[var(--ms-error)] hover:bg-[var(--ms-error)]/15"
              style={{ background: "rgba(239,68,68,0.1)" }}
            >
              Select transcriptions to delete
            </button>
          </div>
        </div>
      </section>
    </div>
  );
}

type LocalModelStatus = {
  total_bytes: number;
  installed_bytes: number;
  installed: boolean;
  downloading: boolean;
};

const mb = (bytes: number) =>`${Math.round(bytes / 1_000_000)} MB`;

/** Optional on-device speech + cleanup. Size is shown before download; cloud stays the fallback. */
function LocalModelSection() {
  const [status, setStatus] = useState<LocalModelStatus | null>(null);
  const [useLocal, setUseLocal] = useState(false);
  const [done, setDone] = useState(0);
  const [error, setError] = useState("");
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [paid, setPaid] = useState(false);

  const refresh = async () => {
    const plan = await invoke<{ tier: string; daily_seconds_limit: number | null }>("get_plan_status");
    setPaid(plan.tier !== "free" || plan.daily_seconds_limit == null);
    const s = await invoke<LocalModelStatus>("local_model_status");
    setStatus(s);
    setDone(s.installed_bytes);
    setUseLocal(s.installed && (await invoke<string>("get_setting", { key: "use_local_model" })) === "true");
  };

  useEffect(() => {
    void refresh();
    const un = listen<{ done: number; total: number }>("local-model-progress", (e) => setDone(e.payload.done));
    return () => {
      void un.then((f) => f());
    };
  }, []);

  if (!status) return null;
  const downloading = status.downloading;
  const pct = status.total_bytes ? Math.min(100, Math.round((done / status.total_bytes) * 100)) : 0;

  const download = async () => {
    setError("");
    setStatus({ ...status, downloading: true });
    try {
      await invoke("local_model_download");
    } catch (e) {
      setError(String(e));
    }
    await refresh();
  };

  const remove = async () => {
    setConfirmDelete(false);
    setError("");
    try {
      await invoke("local_model_delete");
    } catch (e) {
      setError(String(e));
    }
    await refresh();
  };

  const toggle = async () => {
    const next = !useLocal;
    try {
      await invoke("set_setting", { key: "use_local_model", value: next ? "true" : "false" });
      setUseLocal(next);
    } catch (e) {
      setError(String(e));
    }
  };

  return (
    <section className="space-y-2.5">
      <h2 className="settings-section-title">Maximus Fast Speech</h2>
      <div className="settings-group">
        <SettingsToggle
          title="Use Maximus Fast Speech"
          desc={
            !paid
              ? "Included with any paid plan: dictate on this PC, even without internet."
              : status.installed
                ? "Transcribe on this PC instead of the cloud. When you're offline it's used automatically, even with this off."
                : "Download Maximus Fast Speech below to dictate without internet."
          }
          checked={useLocal}
          onChange={() => void toggle()}
          disabled={!paid || !status.installed}
        />
        <div className="settings-row settings-row-stack">
          <div className="settings-row-text">
            <div className="settings-row-title">Model files · {mb(status.total_bytes)}</div>
            <div className="settings-row-desc">
              English and 24 European languages (including Russian, Ukrainian and Bulgarian). Your
              dictionary, snippets and style still apply. Other languages keep using the cloud.
              Checked before use.
            </div>
          </div>
          {downloading ? (
            <div className="flex items-center gap-3">
              <div className="flex-1 h-2 rounded-full overflow-hidden" style={{ background: "var(--ms-fill-muted)" }}>
                <div className="h-full bg-[var(--ms-turquoise)]" style={{ width: `${pct}%` }} />
              </div>
              <span className="text-xs tabular-nums shrink-0">
                {mb(done)} / {mb(status.total_bytes)}
              </span>
              <button type="button" className="btn-primary px-4 py-2 text-xs" onClick={() => void invoke("local_model_cancel")}>
                Cancel
              </button>
            </div>
          ) : status.installed ? (
            <button type="button" className="btn-danger-soft px-4 py-2 text-xs self-start" onClick={() => setConfirmDelete(true)}>
              Delete ({mb(status.total_bytes)})
            </button>
          ) : !paid ? null : (
            <button type="button" className="btn-primary px-4 py-2 text-xs self-start" onClick={() => void download()}>
              {status.installed_bytes > 0
                ? `Resume download (${mb(status.total_bytes - status.installed_bytes)} left)`
                : `Download (${mb(status.total_bytes)})`}
            </button>
          )}
          {error ? <div className="text-xs text-[var(--ms-orange)]">{error}</div> : null}
        </div>
      </div>
      <ConfirmModal
        open={confirmDelete}
        title="Delete Maximus Fast Speech?"
        description={`This removes ${mb(status.total_bytes)} of speech files from this PC. Dictation falls back to the cloud, and you can't dictate offline until you download it again.`}
        confirmLabel="Delete"
        destructive
        onCancel={() => setConfirmDelete(false)}
        onConfirm={() => void remove()}
      />
    </section>
  );
}

const CLEANUP_LEVELS = [
  ["light", "Light"],
  ["medium", "Med"],
  ["high", "High"],
] as const;

/** A tiny live mock of the app, rendered with the theme's own colors via a scoped data-theme. */
function ThemeCard({
  theme,
  active,
  title,
  desc,
  onClick,
}: {
  theme: UiTheme;
  active: boolean;
  title: string;
  desc: string;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      onClick={onClick}
      aria-pressed={active}
      className={`theme-card${active ? " is-active" : ""}`}
    >
      <div className="theme-preview" data-theme={theme} aria-hidden>
        <div className="tp-side">
          <i className="tp-logo" />
          <i className="tp-nav is-on" />
          <i className="tp-nav" />
          <i className="tp-nav" />
          <i className="tp-nav" />
        </div>
        <div className="tp-main">
          <i className="tp-heading" />
          <div className="tp-panel">
            <div className="tp-row">
              <i className="tp-line" />
              <i className="tp-switch is-on" />
            </div>
            <div className="tp-row">
              <i className="tp-line is-short" />
              <i className="tp-switch" />
            </div>
          </div>
          <i className="tp-button" />
        </div>
      </div>
      <div className="theme-card-text">
        <span className="theme-card-title">{title}</span>
        <span className="theme-card-desc">{desc}</span>
      </div>
    </button>
  );
}

/** Saved value is 0-100; older builds saved soft/medium/loud. */
function cueVolumePercent(raw: string | null | undefined): number {
  const v = (raw || "").trim().toLowerCase();
  const n = Number(v);
  if (v && Number.isFinite(n)) return Math.min(100, Math.max(0, Math.round(n)));
  if (v === "soft" || v === "low" || v === "quiet") return 30;
  if (v === "loud" || v === "high") return 100;
  return 60;
}

function SettingsToggle({
  title,
  desc,
  checked,
  onChange,
  disabled,
}: {
  title: string;
  desc: string;
  checked: boolean;
  onChange: () => void;
  disabled?: boolean;
}) {
  return (
    <div className={`settings-row${disabled ? " opacity-70" : ""}`}>
      <div className="settings-row-text">
        <div className="settings-row-title">{title}</div>
        <div className="settings-row-desc">{desc}</div>
      </div>
      <Toggle
        checked={checked}
        onChange={onChange}
        label={title}
        disabled={disabled}
      />
    </div>
  );
}

function ModeBtn({
  active,
  title,
  desc,
  onClick,
}: {
  active: boolean;
  title: string;
  desc: string;
  onClick: () => void;
}) {
  return (
    <button
      onClick={onClick}
      className={`text-left p-3 rounded-2xl transition-all ${
        active
          ? "bg-[var(--ms-turquoise-glow)] ring-1 ring-[var(--ms-turquoise)]/40"
          : "text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)]"
      }`}
      style={active ? undefined : { background: "var(--ms-fill-muted)" }}
    >
      <div className={`text-sm font-medium ${active ? "text-[var(--ms-turquoise)]" : ""}`}>
        {title}
      </div>
      <div className="text-[11px] mt-1 opacity-80 leading-snug">{desc}</div>
    </button>
  );
}
