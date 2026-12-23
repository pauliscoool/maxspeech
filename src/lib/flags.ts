const files = import.meta.glob("../assets/flags/*.svg", { eager: true, query: "?url", import: "default" }) as Record<string, string>;

const drawn: Record<string, string> = Object.fromEntries(
  Object.entries(files).map(([path, url]) => [path.split("/").pop()!.replace(".svg", ""), url]),
);

/** Drawn flag per STT language code (assets/flags/<code>.svg). Languages of India share its flag. */
export const FLAGS: Record<string, string> = { ...drawn, gu: drawn.hi, kn: drawn.hi, mr: drawn.hi, ta: drawn.hi, te: drawn.hi };
