import { PLAN_OPTIONS, planPerks, type PlanTier } from "../lib/plan";

export type PlanAction = { label: string; disabled: boolean };

/** One column per plan: price, then every perk with a green check or a grey cross. */
export default function PlanColumns({
  current,
  actionFor,
  onSelect,
}: {
  current: PlanTier | null | undefined;
  actionFor: (tier: PlanTier) => PlanAction;
  onSelect: (tier: PlanTier) => void;
}) {
  return (
    <div className="plan-cols">
      {PLAN_OPTIONS.filter((o) => o.tier !== "starter" || current === "starter").map((opt) => {
        const active = current === opt.tier;
        const action = actionFor(opt.tier);
        const [amount] = opt.price.split("/");
        return (
          <div key={opt.tier} className={`plan-col${active ? " plan-col--active" : ""}`}>
            <div className="plan-col-head">
              <span className="plan-col-name">{opt.label}</span>
              {active ? <span className="plan-col-badge">Current</span> : null}
            </div>
            <div className="plan-col-price">
              {amount}
              <span>{opt.tier === "free" ? "forever" : "/mo"}</span>
            </div>
            <ul className="plan-perks">
              {planPerks(opt.tier).map((perk) => (
                <li key={perk.label} className={perk.included ? "plan-perk" : "plan-perk plan-perk--no"}>
                  <span className="plan-perk-icon" aria-label={perk.included ? "Included" : "Not included"}>
                    {perk.included ? (
                      <svg viewBox="0 0 16 16" width="10" height="10" aria-hidden>
                        <path d="M3.5 8.5l3 3 6-7" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" />
                      </svg>
                    ) : (
                      <svg viewBox="0 0 16 16" width="9" height="9" aria-hidden>
                        <path d="M4 4l8 8M12 4l-8 8" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
                      </svg>
                    )}
                  </span>
                  {perk.label}
                </li>
              ))}
            </ul>
            <button
              type="button"
              className={`plan-col-btn${active ? " plan-col-btn--current" : ""}`}
              disabled={action.disabled}
              onClick={() => onSelect(opt.tier)}
            >
              {action.label}
            </button>
          </div>
        );
      })}
    </div>
  );
}
