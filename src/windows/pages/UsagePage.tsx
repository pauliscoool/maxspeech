import type { AuthUser } from "../../lib/auth";
import { t } from "../../lib/i18n";
import type { PlanStatus } from "../../lib/plan";
import UsageTab from "./UsageTab";

export default function UsagePage({
  authUser,
  plan,
  onPlanChanged,
}: {
  authUser?: AuthUser | null;
  plan: PlanStatus | null;
  onPlanChanged: () => void;
}) {
  return (
    <div className="page-shell space-y-7">
      <header>
        <h1 className="page-title">{t("nav_usage")}</h1>
        <p className="page-subtitle">
          {t("usage_sub")}
        </p>
      </header>
      <UsageTab authUser={authUser} plan={plan} onPlanChanged={onPlanChanged} />
    </div>
  );
}
