import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { scheduleCloudSettingsPush } from "../../../lib/cloudSync";
import { t } from "../../../lib/i18n";
import { detectOs, formatHotkey, isMac } from "../../../lib/platform";
import { Note, Row, Section, type Settings } from "./parts";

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
    : // Ctrl+Space switches the keyboard language on a Mac.
      ALL_PRESET_KEYS.filter((k) => k !== "ctrl+super" && !(isMac && k === "ctrl+space"));

export default function HotkeyPage({ s, hotkey, setHotkey, onChanged }: {
  /** Without it the mouse button section is left out (first setup). */
  s?: Settings;
  hotkey: string;
  setHotkey: (combo: string) => void;
  onChanged: () => void;
}) {
  const [mode, setMode] = useState("");
  const [capturing, setCapturing] = useState(false);
  const [msg, setMsg] = useState({ text: "", error: false });

  useEffect(() => {
    invoke<string>("get_hotkey_mode")
      .then((m) => setMode(m === "toggle" ? "toggle" : "hold"))
      .catch(() => setMode("hold"));
  }, []);

  async function apply(combo: string) {
    try {
      await invoke("set_hotkey", { shortcut: combo });
      setHotkey(combo);
      setMsg({ text: t("hotkey_set", formatHotkey(combo)), error: false });
      scheduleCloudSettingsPush();
      onChanged();
    } catch (err) {
      setMsg({ text: t("hotkey_failed", String(err)), error: true });
    }
  }

  useEffect(() => {
    if (!capturing) return;
    const onKey = (e: KeyboardEvent) => {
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

      if (["control", "shift", "alt", "meta"].includes(k)) {
        // Modifier-only (e.g. Ctrl+Win): accept when 2+ modifiers are held.
        // Ctrl+Alt alone is intentionally blocked.
        if (parts.length < 2 || parts.join("+") === "ctrl+alt") return;
      } else {
        const key = k === " " ? "space" : k.replace("arrow", "");
        if (key.length !== 1 && !key.startsWith("f") && !["space", "tab", "enter", "backspace"].includes(key)) return;
        parts.push(key);
      }
      setCapturing(false);
      void apply(parts.join("+"));
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [capturing, onChanged]);

  async function applyMode(next: string) {
    setMode(next);
    await invoke("set_hotkey_mode", { mode: next });
    scheduleCloudSettingsPush();
    onChanged();
  }

  return (
    <>
      {isMac ? <TypingPermission /> : null}
      <Section>
        <Row
          title={t("hotkey_shortcut")}
          desc={<span className="text-[var(--ms-turquoise)] font-medium" dir="ltr">{formatHotkey(hotkey)}</span>}
        >
          <button
            type="button"
            onClick={() => {
              setMsg({ text: "", error: false });
              setCapturing(true);
            }}
            className={`px-3.5 py-1.5 text-xs rounded-full font-semibold shrink-0 transition-all ${
              capturing ? "bg-[var(--ms-orange)] text-black animate-pulse" : "btn-primary"
            }`}
          >
            {capturing ? t("hotkey_press") : t("change")}
          </button>
        </Row>
        <div className="px-4 pb-4 pt-1 space-y-2">
          <div className="flex flex-wrap gap-1.5">
            {PRESET_KEYS.map((p) => (
              <button
                key={p}
                type="button"
                dir="ltr"
                onClick={() => void apply(p)}
                className={`text-[11px] px-2.5 py-1.5 rounded-full transition-colors ${
                  hotkey === p
                    ? "bg-[var(--ms-turquoise-glow)] text-[var(--ms-turquoise)]"
                    : "bg-[var(--ms-fill-muted)] text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)]"
                }`}
              >
                {formatHotkey(p)}
              </button>
            ))}
          </div>
          <Note {...msg} />
        </div>
      </Section>

      <Section title={t("hotkey_mode")}>
        <div className="p-3 grid grid-cols-2 gap-2">
          <ModeBtn active={mode === "hold"} title={t("hotkey_hold")} desc={t("hotkey_hold_sub")} onClick={() => void applyMode("hold")} />
          <ModeBtn active={mode === "toggle"} title={t("hotkey_toggle")} desc={t("hotkey_toggle_sub")} onClick={() => void applyMode("toggle")} />
        </div>
      </Section>

      {s && !isMac ? <Section title={t("hotkey_mouse")}>
        <div className="p-3 grid grid-cols-4 gap-2">
          {[
            ["", t("off")],
            ["middle", t("mouse_middle")],
            ["x1", t("mouse_side", 4)],
            ["x2", t("mouse_side", 5)],
          ].map(([value, label]) => (
            <button
              key={value || "off"}
              type="button"
              aria-pressed={s.get("mouse_hotkey") === value}
              onClick={() => void s.set("mouse_hotkey", value)}
              className={`min-h-[44px] px-1 rounded-xl text-sm transition-colors ${
                s.get("mouse_hotkey") === value
                  ? "bg-[var(--ms-turquoise)]/15 text-[var(--ms-turquoise)]"
                  : "bg-[var(--ms-fill-muted)] text-[var(--ms-text-soft)] hover:text-[var(--ms-text)]"
              }`}
            >
              {label}
            </button>
          ))}
        </div>
      </Section> : null}
    </>
  );
}

/** macOS pastes into other apps only after the user allowed it once. Gone when that is done. */
function TypingPermission() {
  const [allowed, setAllowed] = useState(true);

  useEffect(() => {
    const look = () => void invoke<boolean>("typing_allowed", { ask: false }).then(setAllowed).catch(() => {});
    look();
    const timer = window.setInterval(look, 1500);
    return () => window.clearInterval(timer);
  }, []);

  if (allowed) return null;
  return (
    <Section>
      <Row title={t("mac_typing")} desc={t("mac_typing_sub")}>
        <button
          type="button"
          className="btn-primary min-h-[44px] px-4 text-sm shrink-0"
          onClick={() => void invoke("typing_allowed", { ask: true }).catch(() => {})}
        >
          {t("mac_allow")}
        </button>
      </Row>
    </Section>
  );
}

function ModeBtn({ active, title, desc, onClick }: { active: boolean; title: string; desc: string; onClick: () => void }) {
  return (
    <button
      type="button"
      aria-pressed={active}
      onClick={onClick}
      className={`text-start p-3 rounded-2xl transition-all ${
        active
          ? "bg-[var(--ms-turquoise-glow)] ring-1 ring-[var(--ms-turquoise)]/40"
          : "bg-[var(--ms-fill-muted)] text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)]"
      }`}
    >
      <div className={`text-sm font-medium ${active ? "text-[var(--ms-turquoise)]" : ""}`}>{title}</div>
      <div className="text-[11px] mt-1 opacity-80 leading-snug">{desc}</div>
    </button>
  );
}
