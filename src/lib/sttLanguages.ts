import { locale } from "./i18n";

/** Speech languages shown in Settings. Keep in step with deepgram.rs `ALLOWED_CODES` and Android `SttLanguages.ALL`. */
export type SttLanguage = {
  code: string;
  label: string;
  /** Included in Deepgram Nova-3 `language=multi` code-switching. */
  multi: boolean;
};

export const STT_LANGUAGES: SttLanguage[] = [
  { code: "en", label: "English", multi: true },
  { code: "es", label: "Spanish", multi: true },
  { code: "zh", label: "Chinese (Mandarin)", multi: false },
  { code: "hi", label: "Hindi", multi: true },
  { code: "ar", label: "Arabic", multi: false },
  { code: "fr", label: "French", multi: true },
  { code: "pt", label: "Portuguese", multi: true },
  { code: "ru", label: "Russian", multi: true },
  { code: "de", label: "German", multi: true },
  { code: "ja", label: "Japanese", multi: true },
  { code: "ko", label: "Korean", multi: false },
  { code: "it", label: "Italian", multi: true },
  { code: "tr", label: "Turkish", multi: false },
  { code: "vi", label: "Vietnamese", multi: false },
  { code: "pl", label: "Polish", multi: false },
  { code: "uk", label: "Ukrainian", multi: false },
  { code: "nl", label: "Dutch", multi: true },
  { code: "id", label: "Indonesian", multi: false },
  { code: "th", label: "Thai", multi: false },
  { code: "bg", label: "Bulgarian", multi: false },
  { code: "af", label: "Afrikaans", multi: false },
  { code: "be", label: "Belarusian", multi: false },
  { code: "bn", label: "Bengali", multi: false },
  { code: "bs", label: "Bosnian", multi: false },
  { code: "ca", label: "Catalan", multi: false },
  { code: "zh-hk", label: "Chinese (Cantonese)", multi: false },
  { code: "hr", label: "Croatian", multi: false },
  { code: "cs", label: "Czech", multi: false },
  { code: "da", label: "Danish", multi: false },
  { code: "et", label: "Estonian", multi: false },
  { code: "fi", label: "Finnish", multi: false },
  { code: "gl", label: "Galician", multi: false },
  { code: "el", label: "Greek", multi: false },
  { code: "gu", label: "Gujarati", multi: false },
  { code: "he", label: "Hebrew", multi: false },
  { code: "hu", label: "Hungarian", multi: false },
  { code: "kn", label: "Kannada", multi: false },
  { code: "lv", label: "Latvian", multi: false },
  { code: "lt", label: "Lithuanian", multi: false },
  { code: "mk", label: "Macedonian", multi: false },
  { code: "ms", label: "Malay", multi: false },
  { code: "mr", label: "Marathi", multi: false },
  { code: "no", label: "Norwegian", multi: false },
  { code: "fa", label: "Persian", multi: false },
  { code: "ro", label: "Romanian", multi: false },
  { code: "sr", label: "Serbian", multi: false },
  { code: "sk", label: "Slovak", multi: false },
  { code: "sl", label: "Slovenian", multi: false },
  { code: "sv", label: "Swedish", multi: false },
  { code: "tl", label: "Tagalog", multi: false },
  { code: "ta", label: "Tamil", multi: false },
  { code: "te", label: "Telugu", multi: false },
  { code: "zu", label: "Zulu", multi: false },
];

/** The language's name in the app's own language; the browser engine knows them all. */
export function sttLanguageName(l: SttLanguage): string {
  const tag = locale();
  if (tag.startsWith("en")) return l.label;
  const name = new Intl.DisplayNames([tag], { type: "language" }).of(l.code === "zh-hk" ? "yue" : l.code) ?? l.label;
  return name.charAt(0).toLocaleUpperCase(tag) + name.slice(1);
}

export const MAX_STT_LANGUAGES = 5;

export const DEFAULT_STT_LANGUAGES = ["en"];

/** When multilingual is off, keep a single language — prefer English if present. */
export function monolingualLanguages(codes: string[]): string[] {
  const unique = [...new Set(codes.map((c) => c.trim().toLowerCase()).filter(Boolean))];
  if (unique.length === 0) return [...DEFAULT_STT_LANGUAGES];
  if (unique.length === 1) return unique;
  if (unique.includes("en")) return ["en"];
  return [unique[0]];
}

export function parseSttLanguages(raw: string | null | undefined): string[] {
  if (!raw || !raw.trim()) return [...DEFAULT_STT_LANGUAGES];
  try {
    const parsed = JSON.parse(raw) as unknown;
    if (Array.isArray(parsed)) {
      const allowed = new Set(STT_LANGUAGES.map((l) => l.code));
      const codes = parsed
        .filter((c): c is string => typeof c === "string")
        .map((c) => c.trim().toLowerCase())
        .filter((c) => allowed.has(c));
      const unique = [...new Set(codes)].slice(0, MAX_STT_LANGUAGES);
      return unique.length > 0 ? unique : [...DEFAULT_STT_LANGUAGES];
    }
  } catch {
    // fall through — comma-separated
  }
  const allowed = new Set(STT_LANGUAGES.map((l) => l.code));
  const codes = raw
    .split(/[,+\s]+/)
    .map((c) => c.trim().toLowerCase())
    .filter((c) => allowed.has(c));
  const unique = [...new Set(codes)].slice(0, MAX_STT_LANGUAGES);
  return unique.length > 0 ? unique : [...DEFAULT_STT_LANGUAGES];
}
