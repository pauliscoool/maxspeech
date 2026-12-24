import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { BookA, ChevronLeft, ListOrdered, WandSparkles } from "lucide-react";
import AppleSpinner from "../components/AppleSpinner";
import AuthPanel from "../components/AuthPanel";
import ThemeWipe from "../components/ThemeWipe";
import { scheduleCloudSettingsPush } from "../lib/cloudSync";
import { RETURNING_KEY, askWebsite, speechFor, suggestLanguage, type WebAnswer } from "../lib/firstRun";
import { APP_LANGUAGES, locale, rich, t, useLanguage, type TextKey } from "../lib/i18n";
import { formatHotkey } from "../lib/platform";
import { STT_LANGUAGES } from "../lib/sttLanguages";
import HotkeyPage from "./pages/settings/HotkeyPage";
import MicPage from "./pages/settings/MicPage";
import SpeechLanguagesPage from "./pages/settings/SpeechLanguagesPage";
import { AppearancePage, CleanupSection, GeneralPage, cleanupLevel } from "./pages/settings/pages";
import { LanguageOption, Row, Section, Segments, isOn, type Settings } from "./pages/settings/parts";
import { useSettings } from "./pages/settings/useSettings";

const STEPS = ["welcome", "account", "speech", "mic", "text", "look", "start", "try", "done"] as const;
type Step = (typeof STEPS)[number];

const CODES = APP_LANGUAGES.map(([code]) => code);
const noop = () => {};

/** The first setup: one decision per screen, everything already has a good default. */
export default function Onboarding({ signedIn }: { signedIn: boolean }) {
  const shown = useLanguage();
  const [step, setStep] = useState<Step>("welcome");
  const [answer, setAnswer] = useState<WebAnswer | null>(null);
  const languageTouched = useRef(false);
  const { s, plan, hotkey, setHotkey, load } = useSettings();
  const heading = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!localStorage.getItem(RETURNING_KEY)) void askWebsite().then(setAnswer);
  }, []);

  useEffect(() => {
    if (!s || !answer) return;
    const moved = languageTouched.current || step !== "welcome" || s.get("ui_language") !== "";
    void invoke<string>("get_app_language")
      .catch(() => navigator.language)
      .then((system) => {
        const code = suggestLanguage(system, answer, moved || languageTouched.current, CODES);
        if (code) pickLanguage(code);
      });
  }, [answer, s, step]);

  // Screen readers continue at the new step instead of on the button that is gone.
  useEffect(() => {
    if (step !== "welcome" && step !== "account" && step !== "try") heading.current?.focus();
  }, [step]);

  // The picked language moves to the top of the list; follow it.
  useEffect(() => heading.current?.scrollTo(0, 0), [shown]);

  function pickLanguage(code: string) {
    languageTouched.current = true;
    void s?.set("ui_language", code);
  }

  /** Dictation starts in the app's language, unless this account or PC already has one. */
  async function openSpeech() {
    try {
      if (!localStorage.getItem(RETURNING_KEY) && !(await invoke<string | null>("get_setting", { key: "stt_languages" }))) {
        const code = speechFor(
          await invoke<string>("get_app_language"),
          STT_LANGUAGES.map((l) => l.code),
        );
        if (code) await invoke("set_setting", { key: "stt_languages", value: JSON.stringify([code]) });
      }
    } catch (e) {
      console.error("Could not preselect the dictation language", e);
    }
    // Signing in may have brought settings from another PC.
    await load();
    setStep("speech");
  }

  function next() {
    languageTouched.current = true;
    if (step === "welcome" && signedIn) void openSpeech();
    else setStep(STEPS[STEPS.indexOf(step) + 1]);
  }

  if (!s) {
    return (
      <div className="flex h-screen items-center justify-center bg-[var(--ms-bg)]">
        <AppleSpinner size={28} />
      </div>
    );
  }

  const index = STEPS.indexOf(step);
  return (
    <div className="onb flex flex-col h-screen bg-[var(--ms-bg)] text-[var(--ms-text)] relative overflow-hidden">
      <ThemeWipe />
      <div className="relative z-10 grid grid-cols-[2.75rem_1fr_2.75rem] items-center px-4 pt-2 shrink-0">
        <div>
          {index > 0 ? (
            <button
              type="button"
              className="settings-back onb-back"
              aria-label={t("back")}
              onClick={() => setStep(step === "speech" ? "welcome" : STEPS[index - 1])}
            >
              <ChevronLeft size={20} aria-hidden />
            </button>
          ) : null}
        </div>
        <div className="flex justify-center gap-1.5 h-11 items-center" role="img" aria-label={t("onb_step", index + 1, STEPS.length)}>
          {STEPS.map((id, i) => (
            <span key={id} className={`onb-dot${i <= index ? " is-on" : ""}`} />
          ))}
        </div>
      </div>

      <div className="relative z-10 flex-1 min-h-0 overflow-y-auto px-6 pb-4 page-enter" key={step} ref={heading} tabIndex={-1}>
        <div className="max-w-lg mx-auto space-y-4">
          {step === "welcome" && <LanguageStep shown={shown} onPick={pickLanguage} />}
          {step === "account" && (
            <div className="flex justify-center py-2">
              <AuthPanel onAuthed={() => void openSpeech()} />
            </div>
          )}
          {step === "speech" && (
            <>
              <Title title="set_speech_languages" body="onb_speech_body" />
              <SpeechLanguagesPage s={s} plan={plan} />
            </>
          )}
          {step === "mic" && (
            <>
              <Title title="auth_mic_title" />
              <MicPage />
            </>
          )}
          {step === "text" && <TextStep s={s} />}
          {step === "look" && (
            <>
              <Title title="set_appearance" />
              <AppearancePage />
            </>
          )}
          {step === "start" && (
            <>
              <Title title="onb_hotkey" />
              <HotkeyPage hotkey={hotkey} setHotkey={setHotkey} onChanged={noop} />
              <GeneralPage s={s} />
            </>
          )}
          {step === "try" && <TryStep hotkey={hotkey} />}
          {step === "done" && <DoneStep />}
        </div>
      </div>

      {step === "account" ? null : (
        <div className="relative z-10 shrink-0 flex justify-end px-6 py-3 border-t border-[var(--ms-row-border)]">
          <button
            type="button"
            className="btn-primary min-h-[44px] px-6 text-sm"
            onClick={() => (step === "done" ? void invoke("complete_onboarding") : next())}
          >
            {t(step === "done" ? "onb_finish" : "next")}
          </button>
        </div>
      )}
    </div>
  );
}

function Title({ title, body }: { title: TextKey; body?: TextKey }) {
  return (
    <header>
      <h1 className="page-title">{t(title)}</h1>
      {body ? <p className="page-subtitle">{t(body)}</p> : null}
    </header>
  );
}

function LanguageStep({ shown, onPick }: { shown: string; onPick: (code: string) => void }) {
  const names = new Intl.DisplayNames([locale()], { type: "language" });
  const rows = [...APP_LANGUAGES].sort((a, b) => Number(b[0] === shown) - Number(a[0] === shown));
  return (
    <>
      <div className="flex items-center gap-4">
        <img src="/logo.png" srcSet="/logo.png 1x, /logo@2x.png 2x" alt="" width={52} height={52} className="rounded-xl" draggable={false} />
        <Title title="onb_language_title" body="onb_language_body" />
      </div>
      <div className="lang-grid" role="radiogroup" aria-label={t("set_language")}>
        {rows.map(([code, name]) => (
          <LanguageOption
            key={code}
            label={name}
            hint={names.of(code) ?? ""}
            active={code === shown}
            role="radio"
            onClick={() => onPick(code)}
          />
        ))}
      </div>
    </>
  );
}

type AppProfile = { id: number; exe_pattern: string; title_pattern: string; tone: string };

const APP_GROUPS: { title: TextKey; match: RegExp }[] = [
  { title: "group_messaging", match: /discord|slack|telegram|whatsapp|signal|messenger|teams/i },
  { title: "group_email", match: /mail|outlook|thunderbird/i },
];

/** Cleanup with a before/after example, and the tone for chats and email (the same app list as the Style page). */
function TextStep({ s }: { s: Settings }) {
  const [profiles, setProfiles] = useState<AppProfile[]>([]);

  useEffect(() => {
    invoke<AppProfile[]>("get_app_profiles")
      .then(setProfiles)
      .catch((e) => console.error("Could not load the app styles", e));
  }, []);

  async function setTone(group: AppProfile[], tone: string) {
    const ids = new Set(group.map((p) => p.id));
    setProfiles((all) => all.map((p) => (ids.has(p.id) ? { ...p, tone } : p)));
    await Promise.all(group.map(({ id }) => invoke("update_app_profile", { id, tone, enabled: null })));
    scheduleCloudSettingsPush();
  }

  return (
    <>
      <Title title="style_setup_title" body="style_setup_body" />
      <CleanupSection s={s} />
      {isOn(s, "ai_enhance", true) ? (
        <div className="settings-group p-4 space-y-3 text-sm leading-relaxed">
          <div>
            <div className="settings-row-desc">{t("onb_you_say")}</div>
            <p className="text-[var(--ms-text-dim)]">{t("onb_sample")}</p>
          </div>
          <div aria-live="polite">
            <div className="text-xs text-[var(--ms-turquoise)]">{t("onb_you_get")}</div>
            <p>{t(`onb_sample_${cleanupLevel(s)}`)}</p>
          </div>
        </div>
      ) : null}
      <Section>
        {APP_GROUPS.map(({ title, match }) => {
          const group = profiles.filter((p) => match.test(p.title_pattern || p.exe_pattern));
          return group.length > 0 ? (
            <Row key={title} title={t(title)} desc="">
              <Segments
                label={t(title)}
                options={(["casual", "default", "formal"] as const).map((value) => ({ value, label: t(`tone_${value}`) }))}
                value={group[0].tone}
                onPick={(tone) => void setTone(group, tone).catch((e) => console.error("Could not save a style", e))}
              />
            </Row>
          ) : null;
        })}
      </Section>
    </>
  );
}

function TryStep({ hotkey }: { hotkey: string }) {
  const [text, setText] = useState("");
  const [mode, setMode] = useState("hold");

  useEffect(() => {
    invoke<string>("get_hotkey_mode")
      .then(setMode)
      .catch(() => setMode("hold"));
  }, []);

  return (
    <>
      <header>
        <h1 className="page-title">{t("onb_try_title")}</h1>
        <p className="page-subtitle">
          {rich(
            mode === "toggle" ? "onb_try_toggle" : "onb_try_hold",
            <kbd dir="ltr" className="px-2 py-0.5 rounded bg-[var(--ms-surface)] border border-[var(--ms-border)] text-xs text-[var(--ms-turquoise)]">
              {formatHotkey(hotkey)}
            </kbd>,
          )}
        </p>
      </header>
      <p className="text-lg leading-relaxed">{t("onb_sample")}</p>
      <textarea
        autoFocus
        dir={text ? "auto" : undefined}
        value={text}
        onChange={(e) => setText(e.target.value)}
        aria-label={t("onb_try_title")}
        placeholder={t("onb_try_hint")}
        className="input-field w-full min-h-[7rem] p-3 text-sm leading-relaxed resize-none"
      />
      <p role="status" className="text-sm text-[var(--ms-turquoise)] min-h-5">
        {text.trim() ? t("onb_try_good") : ""}
      </p>
    </>
  );
}

function DoneStep() {
  return (
    <>
      <Title title="onb_ready" body="onb_done_body" />
      <div className="settings-group">
        {(
          [
            [WandSparkles, "insights_tip_body"],
            [ListOrdered, "home_tip_2"],
            [BookA, "home_tip_3"],
          ] as const
        ).map(([Icon, key]) => (
          <div key={key} className="settings-row !justify-start">
            <Icon size={19} strokeWidth={1.9} className="shrink-0 text-[var(--ms-turquoise)]" aria-hidden />
            <span className="text-sm">{t(key)}</span>
          </div>
        ))}
      </div>
      <p className="settings-row-desc px-1">{t("onb_ready_body")}</p>
    </>
  );
}
