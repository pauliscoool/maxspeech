import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { scheduleCloudSettingsPush } from "../../../lib/cloudSync";
import { t } from "../../../lib/i18n";
import { Note, Section } from "./parts";

type Device = { name: string; is_default: boolean };

function namesMatch(a: string, b: string) {
  const norm = (s: string) =>
    s
      .toLowerCase()
      .replace(/[®™©]/g, " ")
      .replace(/\s+/g, " ")
      .trim();
  return a === b || norm(a) === norm(b);
}

export default function MicPage() {
  const [devices, setDevices] = useState<Device[]>([]);
  const [device, setDevice] = useState("default");
  const [msg, setMsg] = useState({ text: "", error: false });
  const [testing, setTesting] = useState(false);
  const [level, setLevel] = useState(0);

  useEffect(() => {
    void load();
  }, []);

  useEffect(() => {
    if (!testing) {
      setLevel(0);
      return;
    }
    const un = listen<number>("mic-test-level", (e) => setLevel(typeof e.payload === "number" ? e.payload : 0));
    return () => void un.then((f) => f());
  }, [testing]);

  async function load() {
    try {
      const found = await invoke<Device[]>("list_microphones");
      setDevices(found);
      const saved = await invoke<string>("get_microphone");
      if (!saved || saved === "default") {
        setDevice("default");
        return;
      }
      const match = found.find((d) => namesMatch(d.name, saved));
      if (match) {
        setDevice(match.name);
        // Heal stored name to the live device string (trademark glyphs, etc.).
        if (match.name !== saved) await invoke("set_microphone", { device: match.name });
      } else {
        // Keep the preference; don't silently wipe it.
        setDevice(saved);
        setMsg({ text: t("mic_missing", saved), error: false });
      }
    } catch (e) {
      setDevices([]);
      setDevice("default");
      setMsg({ text: t("mic_list_failed", String(e)), error: true });
    }
  }

  async function pick(next: string) {
    setDevice(next);
    setMsg({ text: "", error: false });
    try {
      const saved = (await invoke<string>("set_microphone", { device: next })) || next;
      setDevice(saved);
      scheduleCloudSettingsPush();
      const label = saved === "default" ? t("mic_default") : devices.find((d) => namesMatch(d.name, saved))?.name || saved;
      setMsg({ text: t("mic_saved", label), error: false });
    } catch (e) {
      setMsg({ text: t("mic_set_failed", String(e)), error: true });
      setDevice(await invoke<string>("get_microphone").catch(() => "default"));
    }
  }

  async function test() {
    setTesting(true);
    setMsg({ text: t("mic_testing"), error: false });
    try {
      await load();
      const result = await invoke<{ ok: boolean; message: string }>("test_microphone");
      setMsg({ text: result.message, error: !result.ok });
    } catch (e) {
      setMsg({ text: t("mic_test_failed", String(e)), error: true });
    } finally {
      setTesting(false);
    }
  }

  const standard = devices.find((d) => d.is_default)?.name;
  return (
    <Section title={t("mic_device")}>
      <div className="settings-row settings-row-stack">
        <div className="settings-row-desc">{t("mic_device_sub")}</div>
        <div className="mic-device-list" role="listbox" aria-label={t("mic_device")}>
          <DeviceOption name={t("mic_default")} meta={standard} active={device === "default"} onClick={() => void pick("default")} />
          {devices.map((d) => (
            <DeviceOption
              key={d.name}
              name={d.name}
              meta={d.is_default ? t("mic_default") : undefined}
              active={device !== "default" && namesMatch(device, d.name)}
              onClick={() => void pick(d.name)}
            />
          ))}
          {devices.length === 0 ? <p className="text-xs text-[var(--ms-text-dim)] px-1 py-1">{t("mic_none")}</p> : null}
        </div>
        <div className="flex flex-wrap gap-2 mt-1 items-center">
          <button
            type="button"
            onClick={() => void load().then(() => setMsg({ text: t("mic_refreshed"), error: false }))}
            className="text-[11px] px-2.5 py-1.5 rounded-full bg-[var(--ms-fill-muted)] text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors"
          >
            {t("mic_refresh")}
          </button>
          <button type="button" onClick={() => void test()} disabled={testing} className="btn-primary px-3 py-1.5 text-[11px] disabled:opacity-50">
            {t("mic_test")}
          </button>
          {testing ? (
            <div className="mic-level-track" title={t("mic_level")} aria-hidden>
              <div className="mic-level-fill" style={{ width: `${Math.round(level * 100)}%` }} />
            </div>
          ) : null}
        </div>
        <Note {...msg} />
      </div>
    </Section>
  );
}

function DeviceOption({ name, meta, active, onClick }: { name: string; meta?: string; active: boolean; onClick: () => void }) {
  return (
    <button type="button" role="option" aria-selected={active} className={`mic-device-option${active ? " is-active" : ""}`} onClick={onClick}>
      <span className="mic-device-name">{name}</span>
      {meta ? <span className="mic-device-meta">{meta}</span> : null}
    </button>
  );
}
