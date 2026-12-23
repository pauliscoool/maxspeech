import { Fragment, createElement, useSyncExternalStore, type ReactNode } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import en from "../locales/en.json";

/**
 * The app's own language (menus, buttons, messages). Rust reads the same src/locales files
 * for notifications (src-tauri/src/i18n.rs), and its test checks that no language misses a line.
 */
export type TextKey = keyof typeof en;

/** Same 20 languages as Android `AppLocale.ALL`, each in its own name. */
export const APP_LANGUAGES: [code: string, name: string][] = [
  ["en", "English"],
  ["es", "Español"],
  ["zh", "简体中文"],
  ["hi", "हिन्दी"],
  ["ar", "العربية"],
  ["fr", "Français"],
  ["pt", "Português"],
  ["ru", "Русский"],
  ["de", "Deutsch"],
  ["ja", "日本語"],
  ["ko", "한국어"],
  ["it", "Italiano"],
  ["tr", "Türkçe"],
  ["vi", "Tiếng Việt"],
  ["pl", "Polski"],
  ["uk", "Українська"],
  ["nl", "Nederlands"],
  ["id", "Bahasa Indonesia"],
  ["th", "ไทย"],
  ["bg", "Български"],
];

const files = import.meta.glob<Record<TextKey, string>>(["../locales/*.json", "!../locales/en.json"], { import: "default" });

let lang = "en";
let texts: Record<TextKey, string> = en;
const watchers = new Set<() => void>();

function supported(tag: string): string {
  const code = tag.toLowerCase().split("-")[0];
  return APP_LANGUAGES.some(([c]) => c === code) ? code : "en";
}

/** Loads the picked language, or the one Windows uses. Call before the first render. */
export async function loadLanguage(): Promise<void> {
  // Rust knows the Windows display language; elsewhere the webview does.
  const code = await invoke<string>("get_app_language").catch(() => "");
  const next = supported(code || navigator.language);
  try {
    texts = next === "en" ? en : await files[`../locales/${next}.json`]();
    lang = next;
  } catch (e) {
    console.error("Could not load the language file", next, e);
  }
  document.documentElement.lang = lang;
  document.documentElement.dir = lang === "ar" ? "rtl" : "ltr";
  watchers.forEach((f) => f());
}

/** Every window follows a language change made in Settings. */
export function followLanguage(): void {
  void listen("app-language-changed", () => void loadLanguage()).catch(() => {});
}

/** Re-renders the calling component (and so its children) when the language changes. */
export function useLanguage(): string {
  return useSyncExternalStore(
    (f) => {
      watchers.add(f);
      return () => watchers.delete(f);
    },
    () => lang,
  );
}

export function t(key: TextKey, ...args: (string | number)[]): string {
  return texts[key].replace(/\{(\d)\}/g, (_, n: string) => String(args[Number(n) - 1]));
}

/** Like [t], with an element in place of {1}. */
export function rich(key: TextKey, element: ReactNode): ReactNode {
  const [before, after] = texts[key].split("{1}");
  return createElement(Fragment, null, before, element, after);
}

/** For shown numbers, dates and language names. Arabic keeps 0-9, so they match the digits in its sentences. */
export function locale(): string {
  if (lang === "ar") return "ar-u-nu-latn";
  return navigator.languages.find((l) => l.split("-")[0] === lang) ?? lang;
}
