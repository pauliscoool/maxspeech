import type { CSSProperties, ReactNode } from "react";
import { ChevronRight, type LucideIcon } from "lucide-react";
import Toggle from "../../../components/Toggle";
import { t } from "../../../lib/i18n";

/** Saved settings as Rust stores them, loaded once by SettingsPage. Missing = "". */
export type Settings = {
  get: (key: string) => string;
  /** Shows the new value at once, saves it, and goes back if Rust refuses it. */
  set: (key: string, value: string) => Promise<boolean>;
};

export function MenuRow({ icon: Icon, title, desc, id, onClick }: {
  icon: LucideIcon;
  title: string;
  desc: string;
  id: string;
  onClick: () => void;
}) {
  return (
    <button type="button" className="menu-row" data-menu={id} onClick={onClick}>
      <Icon size={19} strokeWidth={1.9} className="menu-row-icon" aria-hidden />
      <span className="settings-row-text">
        <span className="settings-row-title block">{title}</span>
        <span className="settings-row-desc block truncate">{desc}</span>
      </span>
      <ChevronRight size={16} className="menu-row-arrow" aria-hidden />
    </button>
  );
}

export function Section({ title, children }: { title?: string; children: ReactNode }) {
  return (
    <section className="space-y-2.5">
      {title ? <h2 className="settings-section-title">{title}</h2> : null}
      <div className="settings-group">{children}</div>
    </section>
  );
}

export function Row({ title, desc, children }: { title: string; desc: ReactNode; children?: ReactNode }) {
  return (
    <div className="settings-row">
      <div className="settings-row-text">
        <div className="settings-row-title">{title}</div>
        <div className="settings-row-desc">{desc}</div>
      </div>
      {children}
    </div>
  );
}

export function SettingsToggle({ title, desc, checked, onChange, disabled }: {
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
      <Toggle checked={checked} onChange={onChange} label={title} disabled={disabled} />
    </div>
  );
}

/** A toggle for one saved "true"/"false" setting. `fallback` is what an unsaved value means. */
export function SavedToggle({ s, name, fallback, title, desc }: {
  s: Settings;
  name: string;
  fallback: boolean;
  title: string;
  desc: string;
}) {
  const on = isOn(s, name, fallback);
  return <SettingsToggle title={title} desc={desc} checked={on} onChange={() => void s.set(name, String(!on))} />;
}

export function isOn(s: Settings, name: string, fallback: boolean): boolean {
  return fallback ? s.get(name) !== "false" : s.get(name) === "true";
}

/** Sliding segmented control. */
export function Segments({ label, options, value, onPick }: {
  label: string;
  options: { value: string; label: string }[];
  value: string;
  onPick: (value: string) => void;
}) {
  return (
    <div
      className="seg"
      role="radiogroup"
      aria-label={label}
      style={{ "--seg-i": Math.max(0, options.findIndex((o) => o.value === value)), "--seg-n": options.length } as CSSProperties}
    >
      <span className="seg-thumb" aria-hidden />
      {options.map((o) => (
        <button
          key={o.value || "off"}
          type="button"
          role="radio"
          aria-checked={o.value === value}
          className={`seg-opt${o.value === value ? " is-active" : ""}`}
          onClick={() => onPick(o.value)}
        >
          {o.label}
        </button>
      ))}
    </div>
  );
}

/** One language in a picker: name, the name in the app's language, and a check. */
export function LanguageOption({ flag, label, hint, active, role, disabled, onClick }: {
  flag?: string;
  label: string;
  hint?: string;
  active: boolean;
  role: "radio" | "checkbox";
  disabled?: boolean;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      role={role}
      aria-checked={active}
      className={`lang-opt${active ? " is-active" : ""}`}
      disabled={disabled}
      onClick={onClick}
    >
      {flag ? <img className="lang-flag" src={flag} alt="" width="22" height="15" draggable={false} /> : null}
      <span className="lang-opt-label">
        {label}
        {hint && hint !== label ? <span className="lang-opt-hint">{hint}</span> : null}
      </span>
      <span className="lang-opt-check" aria-hidden>
        <svg viewBox="0 0 16 16" width="10" height="10">
          <path d="M3.5 8.5l3 3 6-7" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </span>
    </button>
  );
}

export function Note({ text, error }: { text: string; error?: boolean }) {
  return text ? (
    <p role="status" className={`text-xs ${error ? "text-[var(--ms-error)]" : "text-[var(--ms-turquoise)]"}`}>{text}</p>
  ) : null;
}

/** "Search languages…" box shared by both language pages. */
export function LanguageSearch({ value, onChange }: { value: string; onChange: (v: string) => void }) {
  return (
    <input
      type="search"
      className="input-field lang-search w-full px-3 py-2.5 text-sm"
      value={value}
      onChange={(e) => onChange(e.target.value)}
      placeholder={t("lang_search")}
      aria-label={t("lang_search")}
    />
  );
}
