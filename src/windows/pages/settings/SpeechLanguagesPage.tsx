import { useMemo, useState } from "react";
import { FLAGS } from "../../../lib/flags";
import { locale, t } from "../../../lib/i18n";
import { tierSupportsMultilingual, type PlanStatus } from "../../../lib/plan";
import {
  MAX_STT_LANGUAGES,
  STT_LANGUAGES,
  monolingualLanguages,
  parseSttLanguages,
  sttLanguageName,
} from "../../../lib/sttLanguages";
import { LanguageOption, LanguageSearch, Section, SettingsToggle, type Settings } from "./parts";

export default function SpeechLanguagesPage({ s, plan }: { s: Settings; plan: PlanStatus | null }) {
  const allowed = tierSupportsMultilingual(plan?.tier);
  const multi = allowed && s.get("stt_multilingual") === "true";
  const picked = parseSttLanguages(s.get("stt_languages"));
  const [query, setQuery] = useState("");
  // Your languages first, but only as the page opens: options must not jump away under the pointer.
  const rows = useMemo(
    () =>
      STT_LANGUAGES.map((l) => ({ code: l.code, english: l.label, name: sttLanguageName(l) })).sort(
        (a, b) => Number(picked.includes(b.code)) - Number(picked.includes(a.code)),
      ),
    [locale()],
  );
  const q = query.trim().toLowerCase();
  const shown = rows.filter((l) => l.name.toLowerCase().includes(q) || l.english.toLowerCase().includes(q));

  async function toggleMulti() {
    if (!(await s.set("stt_multilingual", String(!multi)))) return;
    // Single-language mode: prefer English if it was in the multi list.
    if (multi && picked.length > 1) await s.set("stt_languages", JSON.stringify(monolingualLanguages(picked)));
  }

  function toggle(code: string) {
    let next: string[];
    if (picked.includes(code)) {
      next = picked.filter((c) => c !== code);
      if (next.length === 0) next = ["en"];
    } else {
      next = multi ? [...picked, code] : [code];
    }
    void s.set("stt_languages", JSON.stringify(next));
  }

  return (
    <>
      <Section>
        <SettingsToggle
          title={t("lang_multi")}
          desc={t(allowed ? "lang_multi_sub" : "lang_multi_locked")}
          checked={multi}
          onChange={() => void toggleMulti()}
          disabled={!allowed}
        />
      </Section>
      <Section title={t(multi ? "lang_many" : "lang_one")}>
        <div className="settings-row settings-row-stack">
          <div className="settings-row-desc">{t(multi ? "lang_many_sub" : "lang_one_sub")}</div>
          {multi ? <div className="lang-count">{t("lang_count", picked.length, MAX_STT_LANGUAGES)}</div> : null}
          <LanguageSearch value={query} onChange={setQuery} />
          {shown.length === 0 ? <div className="lang-count">{t("lang_none")}</div> : null}
          <div className="lang-grid">
            {shown.map((l) => {
              const active = picked.includes(l.code);
              return (
                <LanguageOption
                  key={l.code}
                  flag={FLAGS[l.code]}
                  label={l.name}
                  active={active}
                  role={multi ? "checkbox" : "radio"}
                  disabled={multi && !active && picked.length >= MAX_STT_LANGUAGES}
                  onClick={() => toggle(l.code)}
                />
              );
            })}
          </div>
        </div>
      </Section>
    </>
  );
}
