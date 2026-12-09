const files = import.meta.glob("../assets/flags/*.svg", { eager: true, query: "?url", import: "default" }) as Record<string, string>;

/** Drawn flag per STT language code (assets/flags/<code>.svg). */
export const FLAGS: Record<string, string> = Object.fromEntries(
  Object.entries(files).map(([path, url]) => [path.split("/").pop()!.replace(".svg", ""), url]),
);
