import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { locale, t } from "../../lib/i18n";
import { formatWeeklyUsage, weeklyUsagePct, usageMeterTitle, usageResetHint, usageTone, type PlanStatus } from "../../lib/plan";

interface Stats {
  total_words: number;
  total_entries: number;
  days_active: number;
  avg_wpm: number;
}

export default function InsightsPage() {
  const [stats, setStats] = useState<Stats | null>(null);
  const [plan, setPlan] = useState<PlanStatus | null>(null);

  useEffect(() => {
    invoke<Stats>("get_stats").then(setStats).catch(() => {});
    invoke<PlanStatus>("get_plan_status")
      .then(setPlan)
      .catch(() => setPlan(null));
  }, []);

  const showMeter =
    plan?.weekly_limit != null || plan?.daily_seconds_limit != null;
  const pct = plan ? weeklyUsagePct(plan) : null;

  return (
    <div className="page-shell space-y-5">
      <header>
        <h1 className="page-title">{t("tool_insights")}</h1>
        <p className="page-subtitle">{t("insights_body")}</p>
      </header>

      {showMeter && plan && (
        <div className="surface-card p-4 sm:p-5 space-y-3">
          <div className="flex items-baseline justify-between gap-3">
            <div>
              <div className="text-sm font-medium">{usageMeterTitle(plan)}</div>
              <div className="text-[11px] text-[var(--ms-text-dim)] mt-0.5">
                {!plan.can_dictate
                  ? plan.daily_seconds_limit != null
                    ? t("usage_limit_day")
                    : plan.tier === "max"
                    ? t("usage_limit_week")
                    : t("usage_limit_upgrade")
                  : usageResetHint(plan)}
              </div>
            </div>
            <div
              dir="ltr"
              className="text-3xl font-semibold tabular-nums tracking-tight"
              style={{ color: usageTone(pct, plan.can_dictate), transition: "color 0.3s ease" }}
            >
              {formatWeeklyUsage(plan)}
            </div>
          </div>
          <div
            className="h-3 rounded-full overflow-hidden"
            style={{ background: "var(--ms-fill-track)" }}
          >
            <div
              className="h-full rounded-full transition-[width,background-color] duration-150 ease-out"
              style={{ width: `${pct ?? 0}%`, background: usageTone(pct, plan.can_dictate) }}
            />
          </div>
        </div>
      )}

      <div className="grid grid-cols-2 gap-3">
        <InsightCard
          title={t("insights_words")}
          value={stats ? format(stats.total_words) : "—"}
          hint={t("insights_words_hint")}
          accent="turquoise"
        />
        <InsightCard
          title={t("insights_count")}
          value={stats ? String(stats.total_entries) : "—"}
          hint={t("insights_count_hint")}
          accent="orange"
        />
        <InsightCard
          title={t("insights_days")}
          value={stats ? String(stats.days_active) : "—"}
          hint={t("insights_days_hint")}
          accent="turquoise"
        />
        <InsightCard
          title={t("stat_wpm")}
          value={stats && stats.avg_wpm > 0 ? String(stats.avg_wpm) : "—"}
          hint={t("stat_wpm_hint")}
          accent="orange"
        />
      </div>

      <div className="surface-card p-4 sm:p-5">
        <h2 className="text-sm font-medium mb-2">{t("insights_tip")}</h2>
        <p className="text-sm text-[var(--ms-text-dim)] leading-relaxed">
          {t("insights_tip_body")}
        </p>
      </div>
    </div>
  );
}

function InsightCard({
  title,
  value,
  hint,
  accent,
}: {
  title: string;
  value: string;
  hint: string;
  accent: "turquoise" | "orange";
}) {
  return (
    <div className="surface-card p-4">
      <div className="text-xs text-[var(--ms-text-dim)] mb-1.5">{title}</div>
      <div
        className={`text-2xl sm:text-3xl font-semibold tracking-tight ${
          accent === "orange" ? "text-[var(--ms-orange)]" : "text-[var(--ms-turquoise)]"
        }`}
      >
        {value}
      </div>
      <div className="text-[11px] text-[var(--ms-text-dim)] mt-1.5">{hint}</div>
    </div>
  );
}

function format(n: number) {
  return n.toLocaleString(locale(), { notation: "compact", maximumFractionDigits: 1 });
}
