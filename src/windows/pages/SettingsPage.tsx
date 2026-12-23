import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  AudioLines,
  ChevronLeft,
  CircleUser,
  Globe,
  Info,
  Keyboard,
  Languages,
  Mic,
  Palette,
  ShieldCheck,
  SlidersHorizontal,
  Volume2,
  Zap,
} from "lucide-react";
import type { PageId } from "../Shell";
import { scheduleCloudSettingsPush } from "../../lib/cloudSync";
import { APP_LANGUAGES, t, type TextKey } from "../../lib/i18n";
import { tierSupportsMultilingual, type PlanStatus } from "../../lib/plan";
import { defaultHotkey, formatHotkey } from "../../lib/platform";
import { STT_LANGUAGES, monolingualLanguages, parseSttLanguages, sttLanguageName } from "../../lib/sttLanguages";
import type { UpdateInfo } from "../../lib/updater";
import FastPage from "./settings/FastPage";
import HotkeyPage from "./settings/HotkeyPage";
import MicPage from "./settings/MicPage";
import SpeechLanguagesPage from "./settings/SpeechLanguagesPage";
import {
  AboutPage,
  AppLanguagePage,
  AppearancePage,
  DictationPage,
  GeneralPage,
  PrivacyPage,
  SoundPage,
} from "./settings/pages";
import { MenuRow, Section, type Settings } from "./settings/parts";

const SAVED_KEYS = [
  "ui_language",
  "open_window_on_launch",
  "show_live_transcript",
  "ai_enhance",
  "cleanup_level",
  "sound_cue",
  "sound_cue_volume",
  "sound_cue_follow_system",
  "trailing_space",
  "restore_clipboard",
  "mouse_hotkey",
  "stt_multilingual",
  "stt_languages",
];

type SubPage =
  | "language"
  | "appearance"
  | "general"
  | "dictation"
  | "speech"
  | "fast"
  | "hotkey"
  | "mic"
  | "sound"
  | "privacy"
  | "about";

const TITLES: Record<SubPage, TextKey> = {
  language: "set_language",
  appearance: "set_appearance",
  general: "set_general",
  dictation: "set_dictation",
  speech: "set_speech_languages",
  fast: "set_fast",
  hotkey: "set_hotkey",
  mic: "auth_mic_title",
  sound: "set_sound_pc",
  privacy: "set_privacy",
  about: "about_section",
};

/** Matches the .settings-pane transition in index.css. */
const SLIDE_MS = 380;

export default function SettingsPage({ onChanged, onUpdateFound, onNavigate, onEnterSelectDelete }: {
  onChanged: () => void;
  onUpdateFound: (info: UpdateInfo | null) => void;
  onNavigate: (p: PageId) => void;
  onEnterSelectDelete: () => void;
}) {
  const [values, setValues] = useState<Record<string, string> | null>(null);
  const [plan, setPlan] = useState<PlanStatus | null>(null);
  const [hotkey, setHotkey] = useState(defaultHotkey());
  // `page` stays mounted while its pane slides out; `open` says which way things move.
  const [page, setPage] = useState<SubPage | null>(null);
  const [open, setOpen] = useState(false);
  const closing = useRef<number | undefined>(undefined);
  const menuRef = useRef<HTMLDivElement>(null);
  const backRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const loadPlan = () => invoke<PlanStatus>("get_plan_status").catch(() => null);
    void (async () => {
      const [status, combo, ...saved] = await Promise.all([
        loadPlan(),
        invoke<string>("get_hotkey").catch(() => defaultHotkey()),
        ...SAVED_KEYS.map((key) => invoke<string | null>("get_setting", { key }).catch(() => null)),
      ]);
      setPlan(status);
      setHotkey(combo);
      const loaded = Object.fromEntries(SAVED_KEYS.map((key, i) => [key, saved[i] ?? ""]));
      setValues({ ...loaded, ...(await healLanguages(loaded, status)) });
    })();
    const onPlan = () => void loadPlan().then((p) => p && setPlan(p));
    window.addEventListener("maxspeech-plan-changed", onPlan);
    return () => {
      window.removeEventListener("maxspeech-plan-changed", onPlan);
      window.clearTimeout(closing.current);
    };
  }, []);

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
  const s: Settings = useMemo(() => ({ get: (key) => values?.[key] ?? "", set }), [values, set]);

  const back = useCallback(() => {
    setOpen(false);
    window.clearTimeout(closing.current);
    closing.current = window.setTimeout(() => setPage(null), SLIDE_MS + 40);
  }, []);

  function show(next: SubPage) {
    window.clearTimeout(closing.current);
    setPage(next);
    setOpen(true);
  }

  useEffect(() => {
    if (open) backRef.current?.focus({ preventScroll: true });
    else if (page) menuRef.current?.querySelector<HTMLElement>(`[data-menu="${page}"]`)?.focus({ preventScroll: true });
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      // Dialogs and the shortcut recorder handle their own Escape.
      if (e.key === "Escape" && !e.defaultPrevented && !document.querySelector('[role="dialog"]')) back();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, back]);

  if (!values) return null;

  const row = (id: SubPage, icon: typeof Mic, desc: string) => (
    <MenuRow id={id} icon={icon} title={t(TITLES[id])} desc={desc} onClick={() => show(id)} />
  );
  const appLanguage = APP_LANGUAGES.find(([code]) => code === s.get("ui_language"))?.[1] ?? t("set_language_windows");
  const speech = parseSttLanguages(s.get("stt_languages"))
    .flatMap((code) => STT_LANGUAGES.filter((l) => l.code === code))
    .map(sttLanguageName)
    .join(", ");

  const pages: Record<SubPage, () => ReactNode> = {
    language: () => <AppLanguagePage s={s} />,
    appearance: () => <AppearancePage />,
    general: () => <GeneralPage s={s} />,
    dictation: () => <DictationPage s={s} plan={plan} />,
    speech: () => <SpeechLanguagesPage s={s} plan={plan} />,
    fast: () => <FastPage />,
    hotkey: () => <HotkeyPage s={s} hotkey={hotkey} setHotkey={setHotkey} onChanged={onChanged} />,
    mic: () => <MicPage />,
    sound: () => <SoundPage s={s} />,
    privacy: () => (
      <PrivacyPage
        onPickDictations={() => {
          onEnterSelectDelete();
          onNavigate("home");
        }}
      />
    ),
    about: () => <AboutPage onUpdateFound={onUpdateFound} />,
  };

  return (
    <div className={`settings-slide${open ? " is-open" : ""}`}>
      <div ref={menuRef} className="settings-pane settings-pane-menu" inert={open}>
        <div className="page-shell space-y-5">
          <header>
            <h1 className="page-title">{t("tab_settings")}</h1>
            <p className="page-subtitle">{t("set_sub")}</p>
          </header>
          <Section>
            <MenuRow
              id="account"
              icon={CircleUser}
              title={t("set_account")}
              desc={t("set_account_pc_sub")}
              onClick={() => onNavigate("profile")}
            />
          </Section>
          <Section>
            {row("language", Languages, appLanguage)}
            {row("appearance", Palette, t("set_appearance_pc_sub"))}
            {row("general", SlidersHorizontal, t("set_general_pc_sub"))}
          </Section>
          <Section>
            {row("dictation", AudioLines, t("set_dictation_sub"))}
            {row("speech", Globe, speech)}
            {row("fast", Zap, t("set_fast_sub"))}
          </Section>
          <Section>
            {row("hotkey", Keyboard, formatHotkey(hotkey))}
            {row("mic", Mic, t("mic_device"))}
            {row("sound", Volume2, t("set_sound_pc_sub"))}
          </Section>
          <Section>
            {row("privacy", ShieldCheck, t("set_privacy_pc_sub"))}
            {row("about", Info, "MaxSpeech")}
          </Section>
        </div>
      </div>
      {page ? (
        <div key={page} className="settings-pane settings-pane-page" inert={!open}>
          <div className="page-shell space-y-5">
            <header className="flex items-center gap-2">
              <button ref={backRef} type="button" className="settings-back" onClick={back} aria-label={t("back")}>
                <ChevronLeft size={20} aria-hidden />
              </button>
              <h1 className="page-title">{t(TITLES[page])}</h1>
            </header>
            {pages[page]()}
          </div>
        </div>
      ) : null}
    </div>
  );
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
