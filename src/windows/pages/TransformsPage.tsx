import { t, type TextKey } from "../../lib/i18n";

/** The phrases stay English in every app language: that is what Rust listens for. */
const COMMANDS: [say: string, does: TextKey][] = [
  ["make it formal", "command_formal"],
  ["make it shorter", "command_shorter"],
  ["make it casual", "command_casual"],
  ["bullet that", "command_bullets"],
  ["fix grammar", "command_grammar"],
  ["summarize that", "command_summary"],
  ["make it an email", "command_email"],
  ["translate to Spanish", "command_translate"],
  ["all caps", "command_caps"],
  ["scratch that", "command_scratch"],
  ["new line", "command_line"],
];

export default function TransformsPage() {
  return (
    <div className="page-shell space-y-5">
      <header>
        <h1 className="page-title">{t("commands_title")}</h1>
        <p className="page-subtitle">{t("commands_body")}</p>
      </header>

      <div className="space-y-2">
        {COMMANDS.map(([say, does]) => (
          <div
            key={say}
            className="surface-card p-3.5 sm:p-4 flex flex-col sm:flex-row sm:items-start gap-2 sm:gap-4"
          >
            <code
              dir="ltr"
              className="text-xs px-2 py-1 rounded-lg text-[var(--ms-turquoise)] shrink-0 w-fit"
              style={{ background: "var(--ms-kbd-bg)" }}
            >
              &quot;{say}&quot;
            </code>
            <p className="text-sm text-[var(--ms-text-dim)] leading-snug">{t(does)}</p>
          </div>
        ))}
      </div>

      <p className="text-xs text-[var(--ms-text-dim)] leading-relaxed">
        {t("commands_more")} {t("commands_limit")}
      </p>
    </div>
  );
}
