import { useEffect, useState } from "react";
import { t } from "../../lib/i18n";

const SCRATCHPAD_KEY = "maxspeech_scratchpad";

export default function ScratchpadPage() {
  const [text, setText] = useState(() => localStorage.getItem(SCRATCHPAD_KEY) ?? "");

  useEffect(() => {
    localStorage.setItem(SCRATCHPAD_KEY, text);
  }, [text]);

  return (
    <div className="page-shell h-full flex flex-col gap-4 !max-w-none">
      <header>
        <h1 className="page-title">{t("tool_scratchpad")}</h1>
        <p className="page-subtitle">
          {t("scratch_sub")}
        </p>
      </header>
      <textarea
        value={text}
        onChange={(e) => setText(e.target.value)}
        placeholder={t("scratch_hint")}
        dir="auto"
        className="input-field flex-1 min-h-[280px] w-full p-4 text-sm leading-relaxed resize-none"
      />
      <div className="flex justify-between text-xs text-[var(--ms-text-dim)]">
        <span>{t("home_words", text.split(/\s+/).filter(Boolean).length)}</span>
        <button
          onClick={() => navigator.clipboard.writeText(text)}
          disabled={!text}
          className="hover:text-[var(--ms-turquoise)] transition-colors disabled:opacity-40"
        >
          {t("scratch_copy")}
        </button>
      </div>
    </div>
  );
}
