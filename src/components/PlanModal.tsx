import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";
import { t } from "../lib/i18n";
import {
  formatWeeklyUsage,
  planLabel,
  type PlanStatus,
  type PlanTier,
} from "../lib/plan";
import {
  canSelectTierWithoutPayment,
  isOwnerAccount,
} from "../lib/planAccess";
import { updateCloudPlan, type AuthUser } from "../lib/auth";
import PlanColumns from "./PlanColumns";
import {
  pullCloudSettings,
  pushCloudSettings,
  syncAllLocalHistoryIfMax,
} from "../lib/cloudSync";
import { supabase } from "../lib/supabase";

export default function PlanModal({
  open,
  plan,
  authUser,
  onClose,
  onChanged,
}: {
  open: boolean;
  plan: PlanStatus | null;
  authUser: AuthUser | null;
  onClose: () => void;
  onChanged: () => void;
}) {
  const [localPlan, setLocalPlan] = useState<PlanStatus | null>(plan);
  const [settingTier, setSettingTier] = useState<PlanTier | null>(null);
  const [planMsg, setPlanMsg] = useState("");

  useEffect(() => {
    if (open) {
      setLocalPlan(plan);
      setPlanMsg("");
      setSettingTier(null);
    }
  }, [open, plan]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !settingTier) onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, settingTier, onClose]);

  // Back from the browser after paying: pick up the plan the Stripe webhook just set.
  useEffect(() => {
    if (!open) return;
    const onFocus = () => {
      void pullCloudSettings()
        .then(() => invoke<PlanStatus>("get_plan_status"))
        .then((next) => {
          setLocalPlan(next);
          window.dispatchEvent(new Event("maxspeech-plan-changed"));
          onChanged();
        })
        .catch(() => undefined);
    };
    window.addEventListener("focus", onFocus);
    return () => window.removeEventListener("focus", onFocus);
  }, [open, onChanged]);

  async function selectTier(tier: PlanTier) {
    if (settingTier || localPlan?.tier === tier) return;
    if (tier !== "free" && !canSelectTierWithoutPayment(authUser?.email, tier)) {
      // The access token travels in the URL fragment, so it never reaches a server log.
      const { data } = await supabase.auth.getSession();
      const token = data.session?.access_token;
      if (!token) {
        setPlanMsg(t("plan_signin_again"));
        return;
      }
      try {
        await openUrl(`https://maxspeech.vercel.app/checkout?tier=${tier}#at=${token}`);
        setPlanMsg(t("plan_checkout_open"));
      } catch (e) {
        setPlanMsg(t("plan_checkout_failed", String(e)));
      }
      return;
    }
    if (tier === "free" && !isOwnerAccount(authUser?.email)) {
      setPlanMsg(t("plan_downgrade"));
      return;
    }
    setSettingTier(tier);
    setPlanMsg("");
    try {
      await invoke("set_plan_tier", { tier });
      await updateCloudPlan(tier);
      await pushCloudSettings();
      if (tier === "max") await syncAllLocalHistoryIfMax();
      const next = await invoke<PlanStatus>("get_plan_status");
      setLocalPlan(next);
      setPlanMsg(
        tier === "max"
          ? t("plan_switched_max")
          : t("plan_switched", planLabel(tier)),
      );
      window.dispatchEvent(new Event("maxspeech-plan-changed"));
      onChanged();
    } catch (e) {
      setPlanMsg(t("plan_set_failed", String(e)));
    } finally {
      setSettingTier(null);
    }
  }

  if (!open) return null;

  return createPortal(
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center p-4 ms-modal-backdrop"
      onClick={() => {
        if (!settingTier) onClose();
      }}
      role="presentation"
    >
      <div
        className="ms-modal surface-card w-full max-w-3xl max-h-[calc(100vh-2rem)] overflow-y-auto p-5 space-y-4"
        onClick={(e) => e.stopPropagation()}
        role="dialog"
        aria-modal="true"
        aria-labelledby="ms-plan-title"
      >
        <div className="space-y-1">
          <h2 id="ms-plan-title" className="text-base font-semibold text-[var(--ms-text)]">
            {t("plan_choose")}
          </h2>
          <p className="text-sm text-[var(--ms-text-dim)] leading-relaxed">
            {localPlan
              ? `${t("plan_now", planLabel(localPlan.tier))}${
                  localPlan.weekly_limit != null || localPlan.daily_seconds_limit != null
                    ? ` · ${formatWeeklyUsage(localPlan)}`
                    : ""
                }`
              : t("plan_pick")}
          </p>
        </div>

        <PlanColumns
          current={localPlan?.tier}
          onSelect={(tier) => void selectTier(tier)}
          actionFor={(tier) => {
            const active = localPlan?.tier === tier;
            const allowed = canSelectTierWithoutPayment(authUser?.email, tier);
            const locked = !active && !allowed && tier === "free";
            const label =
              settingTier === tier
                ? "plan_switching"
                : active
                  ? "plan_current_long"
                  : locked
                    ? "plan_locked"
                    : !allowed
                      ? "plan_upgrade"
                      : "select";
            return { label: t(label), disabled: !!settingTier || active || locked };
          }}
        />

        <p className="text-[11px] text-[var(--ms-text-dim)] leading-relaxed">
          {t(isOwnerAccount(authUser?.email) ? "plan_owner_note" : "plan_payments")}
        </p>
        {planMsg ? (
          <p className="text-xs text-[var(--ms-turquoise)]">{planMsg}</p>
        ) : null}

        <div className="flex justify-end pt-1">
          <button
            type="button"
            onClick={onClose}
            disabled={!!settingTier}
            className="px-3.5 py-1.5 text-xs rounded-full text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors disabled:opacity-50"
            style={{ background: "var(--ms-fill-muted)" }}
          >
            {t("done")}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
