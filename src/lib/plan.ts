export type PlanTier = "free" | "starter" | "pro" | "max";

export type PlanStatus = {
  tier: PlanTier;
  price_usd: number;
  weekly_limit: number | null;
  words_used: number;
  words_remaining: number | null;
  week_starts_at: string;
  can_dictate: boolean;
  bonus_words?: number;
  daily_seconds_limit?: number | null;
  daily_seconds_used?: number;
  seconds_remaining?: number | null;
};

export const PLAN_OPTIONS: {
  tier: PlanTier;
  label: string;
  price: string;
  limit: string;
}[] = [
  { tier: "free", label: "Free", price: "$0", limit: "2 minutes / 24 hours" },
  { tier: "starter", label: "Starter", price: "$3", limit: "4,500 words / week" },
  { tier: "pro", label: "Pro", price: "$5", limit: "10,000 words / week" },
  { tier: "max", label: "Max", price: "$10", limit: "25,000 words / week" },
];

export type Perk = { label: string; included: boolean };

/** What each plan gets, as enforced in code (`plan.rs`, pipeline caps, multilingual gate, Max history sync). */
export function planPerks(tier: PlanTier): Perk[] {
  const paid = tier !== "free";
  return [
    { label: PLAN_OPTIONS.find((o) => o.tier === tier)?.limit ?? "", included: true },
    { label: `Up to ${maxTakeMinutes(tier)} min per recording`, included: true },
    { label: "AI cleanup", included: true },
    { label: "Maximus Fast Speech, works offline", included: paid },
    { label: "Multilingual dictation", included: paid },
    { label: "Cloud history sync", included: tier === "max" },
  ];
}

export function planLabel(tier: PlanTier): string {
  return PLAN_OPTIONS.find((o) => o.tier === tier)?.label ?? "Free";
}

function formatClock(totalSecs: number): string {
  const secs = Math.max(0, Math.floor(totalSecs));
  const m = Math.floor(secs / 60);
  const s = secs % 60;
  return `${m}:${s.toString().padStart(2, "0")}`;
}

export function formatWeeklyUsage(status: PlanStatus): string {
  if (status.daily_seconds_limit != null) {
    return `${formatClock(status.daily_seconds_used ?? 0)} / ${formatClock(status.daily_seconds_limit)}`;
  }
  if (status.weekly_limit == null) return "—";
  return `${status.words_used.toLocaleString()} / ${status.weekly_limit.toLocaleString()}`;
}

export function weeklyUsagePct(status: PlanStatus): number | null {
  if (status.daily_seconds_limit != null && status.daily_seconds_limit > 0) {
    return Math.min(
      100,
      Math.round(((status.daily_seconds_used ?? 0) / status.daily_seconds_limit) * 100),
    );
  }
  if (status.weekly_limit == null || status.weekly_limit <= 0) return null;
  return Math.min(100, Math.round((status.words_used / status.weekly_limit) * 100));
}

export function usageResetHint(status: PlanStatus): string {
  if (status.daily_seconds_limit != null) {
    return "2 minutes every 24 hours";
  }
  return "Resets Monday (UTC)";
}

/** Bar/number color by how much of the allowance is used: calm, then yellow, orange, red. */
export function usageTone(pct: number | null, canDictate = true): string {
  const p = pct ?? 0;
  if (!canDictate || p >= 90) return "var(--ms-error)";
  if (p >= 80) return "var(--ms-warning)";
  if (p >= 60) return "var(--ms-caution)";
  return "var(--ms-turquoise)";
}

export function usageMeterTitle(status: PlanStatus): string {
  return status.daily_seconds_limit != null
    ? `${planLabel(status.tier)} today`
    : `${planLabel(status.tier)} weekly usage`;
}

/** Multilingual / code-switching is Starter+ only. Free = one language. */
/** Longest single recording in minutes (mirrors `PlanTier::max_take_secs`). */
export function maxTakeMinutes(tier: PlanTier | null | undefined): number {
  return tier === "pro" || tier === "max" ? 10 : 5;
}

export function tierSupportsMultilingual(tier: PlanTier | null | undefined): boolean {
  return !!tier && tier !== "free";
}
