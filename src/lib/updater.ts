import { check } from "@tauri-apps/plugin-updater";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { openUrl } from "@tauri-apps/plugin-opener";

export type UpdateInfo = {
  version: string;
  body: string | null;
  currentVersion: string;
};

const UPDATE_WEBSITE_URL = "https://maxspeech.maximus-dev.com/#download";

export const UPDATE_FAILED_MESSAGE =
  "The update didn't go through. Try again, or install it from the website.";

export async function getAppVersion(): Promise<string> {
  try {
    return await getVersion();
  } catch {
    return "0.1.0";
  }
}

/** Newer signed version on our server, or null. Throws when the server can't be reached. */
export async function checkForUpdate(): Promise<UpdateInfo | null> {
  const update = await check({ timeout: 20_000 });
  if (!update) return null;
  const info = {
    version: update.version,
    body: update.body ?? null,
    currentVersion: update.currentVersion,
  };
  await update.close();
  return info;
}

/** Downloads, verifies and installs the newest version. On success the app quits and reopens updated. */
export async function installAvailableUpdate(
  onProgress?: (pct: number | null) => void,
): Promise<void> {
  const unlisten = await listen<number>("installer-download-progress", (ev) =>
    onProgress?.(ev.payload),
  );
  try {
    await invoke("install_update");
  } finally {
    unlisten();
  }
}

export async function openUpdateWebsite(): Promise<void> {
  try {
    await openUrl(UPDATE_WEBSITE_URL);
  } catch (err) {
    console.error("Could not open the download page", err);
  }
}

export function formatUpdateFailure(err: unknown): string {
  const msg = String(err).replace(/^Error:\s*/i, "").trim();
  return /already on the latest/i.test(msg) ? msg : UPDATE_FAILED_MESSAGE;
}
