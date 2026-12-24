import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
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
import { APP_LANGUAGES, t, type TextKey } from "../../lib/i18n";
import { formatHotkey } from "../../lib/platform";
import { STT_LANGUAGES, parseSttLanguages, sttLanguageName } from "../../lib/sttLanguages";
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
import { MenuRow, Section } from "./settings/parts";
import { useSettings } from "./settings/useSettings";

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
  const { s, plan, hotkey, setHotkey } = useSettings();
  // `page` stays mounted while its pane slides out; `open` says which way things move.
  const [page, setPage] = useState<SubPage | null>(null);
  const [open, setOpen] = useState(false);
  const closing = useRef<number | undefined>(undefined);
  const menuRef = useRef<HTMLDivElement>(null);
  const backRef = useRef<HTMLButtonElement>(null);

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

  useEffect(() => () => window.clearTimeout(closing.current), []);

  if (!s) return null;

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
