import { t } from "./i18n";

export type OsKind = "windows" | "macos" | "linux" | "unknown";

/** Best-effort OS detect inside the Tauri WebView. */
export function detectOs(): OsKind {
  const ua = navigator.userAgent.toLowerCase();
  const plat = (navigator.platform || "").toLowerCase();
  if (plat.includes("win") || ua.includes("windows")) return "windows";
  if (plat.includes("mac") || ua.includes("mac")) return "macos";
  if (plat.includes("linux") || ua.includes("linux")) return "linux";
  return "unknown";
}

export const isMac = detectOs() === "macos";

export function defaultHotkey(): string {
  return detectOs() === "windows" ? "ctrl+super" : "ctrl+shift+space";
}

/** Label for the Super/Meta/Cmd key on this OS. */
export function superKeyLabel(os: OsKind = detectOs()): string {
  if (os === "macos") return "Cmd";
  if (os === "linux") return "Super";
  return "Win";
}

export function formatHotkey(raw: string, os: OsKind = detectOs()): string {
  const superLabel = superKeyLabel(os);
  return raw
    .split("+")
    .map((p) => {
      const key = p.trim().toLowerCase();
      if (key === "ctrl" || key === "control") return "Ctrl";
      if (key === "alt" || key === "option") return os === "macos" ? "Option" : "Alt";
      if (key === "shift") return "Shift";
      if (key === "super" || key === "meta" || key === "cmd" || key === "command" || key === "win") {
        return superLabel;
      }
      if (key === "space") return t("key_space");
      return key.length === 1 ? key.toUpperCase() : key.charAt(0).toUpperCase() + key.slice(1);
    })
    .join(" + ");
}
