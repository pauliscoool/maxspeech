/** Set at log out: a PC that was set up before keeps its languages when the setup opens again. */
export const RETURNING_KEY = "maxspeech_returning";

/** `source`: "download" = picked on our website, "country" = where the download came from. */
export type WebAnswer = { lang?: unknown; source?: unknown };

/**
 * First start only: the language to switch to, or null to leave the app as it is (nothing better is known, or the
 * person already moved on). Order: picked on the website, the PC's own language, the country, English.
 * Same rules as Android `FirstRun.suggest`.
 */
export function suggestLanguage(systemTag: string, answer: WebAnswer | null, moved: boolean, codes: string[]): string | null {
  if (moved || !answer || typeof answer.lang !== "string" || !codes.includes(answer.lang)) return null;
  const system = systemTag.toLowerCase().split("-")[0];
  const own = codes.includes(system) ? system : "en";
  const wins = answer.source === "download" || (answer.source === "country" && own === "en");
  return wins && answer.lang !== own ? answer.lang : null;
}

/** The dictation language that goes with a system or app language tag, or null when we can't hear that one. */
export function speechFor(tag: string, codes: string[]): string | null {
  const lang = tag.toLowerCase().split("-")[0];
  const code = { nb: "no", nn: "no", fil: "tl", iw: "he", in: "id" }[lang] ?? lang;
  return codes.includes(code) ? code : null;
}

/** Asks our website once. Every failure is fine: the app then starts in the PC's language. */
export async function askWebsite(): Promise<WebAnswer | null> {
  try {
    const res = await fetch("https://maxspeech.maximus-dev.com/api/first-run", { signal: AbortSignal.timeout(2500) });
    const body: unknown = res.ok ? await res.json() : null;
    return body && typeof body === "object" ? body : null;
  } catch (e) {
    console.info("No language from the website", e);
    return null;
  }
}
