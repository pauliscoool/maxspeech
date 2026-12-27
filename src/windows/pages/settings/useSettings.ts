import { useCallback, useEffect, useMemo, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { scheduleCloudSettingsPush } from "../../../lib/cloudSync";
import { tierSupportsMultilingual, type PlanStatus } from "../../../lib/plan";
import { defaultHotkey } from "../../../lib/platform";
import { monolingualLanguages, parseSttLanguages } from "../../../lib/sttLanguages";
import type { Settings } from "./parts";

const SAVED_KEYS = [
  "ui_language",
  "open_window_on_launch",
  "ai_enhance",
  "cleanup_level",
  "sound_cue",
  "sound_cue_volume",
  "sound_cue_follow_system",
  "trailing_space",
  "restore_clipboard",
  "names_on_screen",
  "keep_corrections",
  "mouse_hotkey",
  "stt_multilingual",
  "stt_languages",
];

const loadPlan = () => invoke<PlanStatus>("get_plan_status").catch(() => null);

/** The saved settings for the Settings pages and the first setup. `s` is null until they are loaded. */
export function useSettings() {
  const [values, setValues] = useState<Record<string, string> | null>(null);
  const [plan, setPlan] = useState<PlanStatus | null>(null);
  const [hotkey, setHotkey] = useState(defaultHotkey());

  const load = useCallback(async () => {
    const [status, combo, ...saved] = await Promise.all([
      loadPlan(),
      invoke<string>("get_hotkey").catch(() => defaultHotkey()),
      ...SAVED_KEYS.map((key) => invoke<string | null>("get_setting", { key }).catch(() => null)),
    ]);
    setPlan(status);
    setHotkey(combo);
    const loaded = Object.fromEntries(SAVED_KEYS.map((key, i) => [key, saved[i] ?? ""]));
    setValues({ ...loaded, ...(await healLanguages(loaded, status)) });
  }, []);

  useEffect(() => {
    void load();
    const onPlan = () => void loadPlan().then((p) => p && setPlan(p));
    window.addEventListener("maxspeech-plan-changed", onPlan);
    return () => window.removeEventListener("maxspeech-plan-changed", onPlan);
  }, [load]);

  const set = useCallback(async (key: string, value: string) => {
    let before = "";
    setValues((v) => {
      before = v?.[key] ?? "";
      return { ...v, [key]: value };
    });
    try {
      await invoke("set_setting", { key, value });
      scheduleCloudSettingsPush();
      return true;
    } catch (e) {
      console.error("Could not save a setting", key, e);
      setValues((v) => ({ ...v, [key]: before }));
      return false;
    }
  }, []);
  const s = useMemo<Settings | null>(() => values && { get: (key) => values[key] ?? "", set }, [values, set]);

  return { s, plan, hotkey, setHotkey, load };
}

/** One language unless multilingual is on and the plan has it; English wins so English speech isn't read as another language. */
async function healLanguages(saved: Record<string, string>, plan: PlanStatus | null): Promise<Record<string, string>> {
  // Without a plan answer, change nothing: the backend may just not be ready.
  if (!plan) return {};
  const healed: Record<string, string> = {};
  const multi = saved.stt_multilingual === "true";
  if (multi && !tierSupportsMultilingual(plan.tier)) healed.stt_multilingual = "false";
  const picked = parseSttLanguages(saved.stt_languages);
  const one = monolingualLanguages(picked);
  if ((!multi || healed.stt_multilingual) && one.join() !== picked.join()) healed.stt_languages = JSON.stringify(one);
  for (const [key, value] of Object.entries(healed)) {
    await invoke("set_setting", { key, value }).catch((e) => console.error("Could not save a setting", key, e));
  }
  return healed;
}
