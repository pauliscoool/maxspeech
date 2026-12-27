import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { disable, enable, isEnabled } from "@tauri-apps/plugin-autostart";
import { openUrl } from "@tauri-apps/plugin-opener";
import ConfirmModal from "../../../components/ConfirmModal";
import { scheduleCloudSettingsPush } from "../../../lib/cloudSync";
import { APP_LANGUAGES, locale, t } from "../../../lib/i18n";
import { isMac } from "../../../lib/platform";
import { maxTakeMinutes, type PlanStatus } from "../../../lib/plan";
import { THEME_OPTIONS, normalizeTheme, persistTheme, type UiTheme } from "../../../lib/theme";
import { checkForUpdate, getAppVersion, type UpdateInfo } from "../../../lib/updater";
import {
  LanguageOption,
  LanguageSearch,
  Note,
  Row,
  SavedToggle,
  Section,
  Segments,
  SettingsToggle,
  isOn,
  type Settings,
} from "./parts";

const quietButton =
  "px-3 py-1.5 text-xs rounded-full shrink-0 bg-[var(--ms-fill-muted)] text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors";

export function AppLanguagePage({ s }: { s: Settings }) {
  const [query, setQuery] = useState("");
  const names = new Intl.DisplayNames([locale()], { type: "language" });
  const q = query.trim().toLowerCase();
  const rows = [
    { code: "", name: t("set_language_windows"), hint: "" },
    ...APP_LANGUAGES.map(([code, name]) => ({ code, name, hint: names.of(code) ?? "" })),
  ].filter((l) => l.name.toLowerCase().includes(q) || l.hint.toLowerCase().includes(q));

  return (
    <Section>
      <div className="settings-row settings-row-stack">
        <div className="settings-row-desc">{t("set_language_sub")}</div>
        <LanguageSearch value={query} onChange={setQuery} />
        {rows.length === 0 ? <div className="lang-count">{t("lang_none")}</div> : null}
        <div className="lang-grid" role="radiogroup" aria-label={t("set_language")}>
          {rows.map((l) => (
            <LanguageOption
              key={l.code}
              label={l.name}
              hint={l.hint}
              active={s.get("ui_language") === l.code}
              role="radio"
              onClick={() => void s.set("ui_language", l.code)}
            />
          ))}
        </div>
      </div>
    </Section>
  );
}

export function AppearancePage() {
  const [theme, setTheme] = useState<UiTheme>(() =>
    normalizeTheme(document.documentElement.getAttribute("data-theme")),
  );
  return (
    <Section title={t("look_theme")}>
      <div className="p-3 grid grid-cols-3 gap-3">
        {THEME_OPTIONS.map((id) => (
          <ThemeCard
            key={id}
            theme={id}
            active={theme === id}
            title={t(`theme_${id}`)}
            desc={t(`theme_${id}_sub`)}
            onClick={() => {
              setTheme(id);
              void persistTheme(id).then(scheduleCloudSettingsPush);
            }}
          />
        ))}
      </div>
    </Section>
  );
}

/** A tiny live mock of the app, rendered with the theme's own colors via a scoped data-theme. */
function ThemeCard({ theme, active, title, desc, onClick }: {
  theme: UiTheme;
  active: boolean;
  title: string;
  desc: string;
  onClick: () => void;
}) {
  return (
    <button type="button" onClick={onClick} aria-pressed={active} className={`theme-card${active ? " is-active" : ""}`}>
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

export function GeneralPage({ s }: { s: Settings }) {
  const [autostart, setAutostart] = useState(false);

  useEffect(() => {
    isEnabled().then(setAutostart).catch(() => {});
  }, []);

  async function toggleAutostart() {
    await (autostart ? disable() : enable());
    setAutostart(!autostart);
    await s.set("launch_at_startup", String(!autostart));
  }

  return (
    <Section>
      <SettingsToggle
        title={t("general_startup")}
        desc={t("general_startup_sub")}
        checked={autostart}
        onChange={() => void toggleAutostart()}
      />
      {autostart ? (
        <div className="settings-nested">
          <SavedToggle
            s={s}
            name="open_window_on_launch"
            fallback={false}
            title={t("general_window")}
            desc={t("general_window_sub")}
          />
        </div>
      ) : null}
    </Section>
  );
}

const CLEANUP_LEVELS = ["light", "medium", "high"] as const;

export function cleanupLevel(s: Settings) {
  return CLEANUP_LEVELS.find((l) => l === s.get("cleanup_level")) ?? "medium";
}

function CleanupLevel({ s }: { s: Settings }) {
  const level = cleanupLevel(s);
  return (
    <div className="settings-row settings-row-stack">
      <Segments
        label={t("clean_title")}
        options={CLEANUP_LEVELS.map((value) => ({ value, label: t(`clean_${value}`) }))}
        value={level}
        onPick={(value) => void s.set("cleanup_level", value)}
      />
      <div className="settings-row-desc text-center">{t(`clean_${level}_sub`)}</div>
    </div>
  );
}

export function CleanupSection({ s }: { s: Settings }) {
  const cleanup = isOn(s, "ai_enhance", true);
  return (
    <Section>
      <SettingsToggle
        title={t("clean_title")}
        desc={t(cleanup ? "clean_sub" : "clean_off")}
        checked={cleanup}
        onChange={() => void s.set("ai_enhance", String(!cleanup))}
      />
      {cleanup ? <CleanupLevel s={s} /> : null}
    </Section>
  );
}

export function DictationPage({ s, plan }: { s: Settings; plan: PlanStatus | null }) {
  return (
    <>
      <CleanupSection s={s} />
      <Section title={t("dict_recording")}>
        <Row title={t("dict_limit")} desc={t("dict_limit_sub", maxTakeMinutes(plan?.tier))}>
          <span className="text-sm text-[var(--ms-text-dim)] shrink-0">
            {t("minutes", maxTakeMinutes(plan?.tier))}
          </span>
        </Row>
      </Section>
      <Section title={t("dict_result")}>
        <SavedToggle s={s} name="trailing_space" fallback title={t("dict_space")} desc={t("dict_space_sub")} />
        <SavedToggle
          s={s}
          name="restore_clipboard"
          fallback={false}
          title={t("dict_clipboard")}
          desc={t("dict_clipboard_sub")}
        />
        {isMac ? null : (
          <SavedToggle
            s={s}
            name="names_on_screen"
            fallback={false}
            title={t("names_screen")}
            desc={t("names_screen_sub")}
          />
        )}
      </Section>
      <CorrectionsSection s={s} />
    </>
  );
}

function CorrectionsSection({ s }: { s: Settings }) {
  const [kept, setKept] = useState(0);
  const [asking, setAsking] = useState(false);
  const [error, setError] = useState("");
  const count = () => void invoke<number>("corrections_count").then(setKept).catch(() => {});
  useEffect(count, []);

  async function deleteAll() {
    setAsking(false);
    setError("");
    try {
      await invoke("corrections_delete_all");
    } catch (e) {
      setError(String(e));
    }
    count();
  }

  return (
    <Section>
      <SavedToggle s={s} name="keep_corrections" fallback={false} title={t("fixes_keep")} desc={t("fixes_keep_sub")} />
      {kept > 0 ? (
        <Row title={t("fixes_kept", kept)} desc={<Note text={error} error />}>
          <button type="button" className="btn-danger-soft px-4 py-2 text-xs shrink-0" onClick={() => setAsking(true)}>
            {t("delete")}
          </button>
        </Row>
      ) : null}
      <ConfirmModal
        open={asking}
        title={t("fixes_kept", kept)}
        description={t("home_no_undo")}
        confirmLabel={t("delete")}
        destructive
        onCancel={() => setAsking(false)}
        onConfirm={() => void deleteAll()}
      />
    </Section>
  );
}

/** Saved value is 0-100; older builds saved soft/medium/loud. */
function cueVolumePercent(raw: string): number {
  const v = raw.trim().toLowerCase();
  const n = Number(v);
  if (v && Number.isFinite(n)) return Math.min(100, Math.max(0, Math.round(n)));
  if (v === "soft" || v === "low" || v === "quiet") return 30;
  if (v === "loud" || v === "high") return 100;
  return 60;
}

export function SoundPage({ s }: { s: Settings }) {
  const on = isOn(s, "sound_cue", false);
  const follow = isOn(s, "sound_cue_follow_system", true);
  const [volume, setVolume] = useState(cueVolumePercent(s.get("sound_cue_volume")));

  async function save(key: string, value: string, play: boolean) {
    if ((await s.set(key, value)) && play) void invoke("preview_sound_cue", { volume: String(volume) });
  }

  return (
    <Section>
      <SettingsToggle
        title={t("sound_title")}
        desc={t("sound_sub")}
        checked={on}
        onChange={() => void save("sound_cue", String(!on), !on)}
      />
      {on ? (
        <>
          <Row title={t("sound_volume")} desc={<span dir="ltr">{volume}%</span>}>
            <input
              type="range"
              className="sound-vol-slider"
              min={0}
              max={100}
              step={5}
              value={volume}
              aria-label={t("sound_volume")}
              onChange={(e) => setVolume(Number(e.currentTarget.value))}
              onPointerUp={() => void save("sound_cue_volume", String(volume), true)}
              onKeyUp={() => void save("sound_cue_volume", String(volume), true)}
            />
          </Row>
          <SettingsToggle
            title={t("sound_follow")}
            desc={t("sound_follow_sub")}
            checked={follow}
            onChange={() => void save("sound_cue_follow_system", String(!follow), true)}
          />
        </>
      ) : null}
    </Section>
  );
}

export function PrivacyPage({ onPickDictations }: { onPickDictations: () => void }) {
  return (
    <>
      <Section title={t("privacy_history")}>
        <Row title={t("privacy_pick")} desc={t("privacy_pick_sub")}>
          <button type="button" className="btn-danger-soft px-4 py-2 text-xs shrink-0" onClick={onPickDictations}>
            {t("select")}
          </button>
        </Row>
        <p className="settings-row-desc px-4 pb-4">
          {t("privacy_recordings")} {t("privacy_sync")}
        </p>
      </Section>
      <Section title={t("privacy_legal")}>
        <Row title={t("about_terms")} desc={t("about_terms_sub")}>
          <button type="button" className={quietButton} onClick={() => void openUrl("https://maxspeech.vercel.app/terms.html")}>
            {t("open_website")}
          </button>
        </Row>
        <Row title={t("about_privacy")} desc={t("about_privacy_sub")}>
          <button type="button" className={quietButton} onClick={() => void openUrl("https://maxspeech.vercel.app/privacy.html")}>
            {t("open_website")}
          </button>
        </Row>
      </Section>
      <p className="settings-row-desc px-1">{t("about_notes_body")}</p>
    </>
  );
}

export function AboutPage({ onUpdateFound }: { onUpdateFound: (info: UpdateInfo | null) => void }) {
  const [version, setVersion] = useState("…");
  const [checking, setChecking] = useState(false);
  const [msg, setMsg] = useState({ text: "", error: false });

  useEffect(() => {
    void getAppVersion().then(setVersion);
  }, []);

  async function check() {
    setChecking(true);
    setMsg({ text: "", error: false });
    try {
      const info = await checkForUpdate();
      // The Shell's banner above this page offers the install.
      onUpdateFound(info);
      if (!info) setMsg({ text: t("about_latest"), error: false });
    } catch {
      setMsg({ text: t("about_check_failed"), error: true });
    } finally {
      setChecking(false);
    }
  }

  return (
    <Section>
      <Row title="MaxSpeech" desc={t("about_version", version)}>
        <button
          type="button"
          onClick={() => void check()}
          disabled={checking}
          className={`update-check-btn${checking ? " is-busy" : ""}`}
          aria-busy={checking}
        >
          {checking ? <span className="ms-spinner" aria-hidden /> : null}
          {t(checking ? "about_checking" : "about_check")}
        </button>
      </Row>
      {checking ? <div className="update-scan" aria-hidden /> : null}
      {msg.text ? (
        <div className="px-4 py-3">
          <Note {...msg} />
        </div>
      ) : null}
    </Section>
  );
}
