import { lazy, startTransition, Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { ChevronsUpDown, CircleUser, Settings } from "lucide-react";
import HomePage from "./pages/HomePage";

/** Loaded on the first visit, or once the window is idle, so no visit waits for its code. */
const LATER = {
  insights: () => import("./pages/InsightsPage"),
  dictionary: () => import("./pages/DictionaryPage"),
  autocorrect: () => import("./pages/AutocorrectPage"),
  snippets: () => import("./pages/SnippetsPage"),
  style: () => import("./pages/StylePage"),
  transforms: () => import("./pages/TransformsPage"),
  scratchpad: () => import("./pages/ScratchpadPage"),
  transcriber: () => import("./pages/TranscriberPage"),
  settings: () => import("./pages/SettingsPage"),
  profile: () => import("./pages/ProfilePage"),
  usage: () => import("./pages/UsagePage"),
};
const InsightsPage = lazy(LATER.insights);
const DictionaryPage = lazy(LATER.dictionary);
const AutocorrectPage = lazy(LATER.autocorrect);
const SnippetsPage = lazy(LATER.snippets);
const StylePage = lazy(LATER.style);
const TransformsPage = lazy(LATER.transforms);
const ScratchpadPage = lazy(LATER.scratchpad);
const TranscriberPage = lazy(LATER.transcriber);
const SettingsPage = lazy(LATER.settings);
const ProfilePage = lazy(LATER.profile);
const UsagePage = lazy(LATER.usage);
import PlanModal from "../components/PlanModal";
import BrandMark from "../components/BrandMark";
import ThemeWipe from "../components/ThemeWipe";
import AppToast from "../components/AppToast";
import AppleSpinner from "../components/AppleSpinner";
import {
  checkForUpdate,
  formatUpdateFailure,
  installAvailableUpdate,
  openUpdateWebsite,
  type UpdateInfo,
} from "../lib/updater";
import {
  usageTone,
  weeklyUsagePct,
  type PlanStatus,
} from "../lib/plan";
import type { AuthUser } from "../lib/auth";
import { syncAllLocalHistoryIfMax } from "../lib/cloudSync";
import { t, type TextKey } from "../lib/i18n";
import { windowReady } from "../lib/windowReady";
import { formatHotkey as formatHotkeyOs, isMac } from "../lib/platform";
import {
  PROFILE_CHANGED_EVENT,
  formatFullName,
  loadProfileIdentity,
  profileInitials,
  type ProfileIdentity,
} from "../lib/profileIdentity";

export type PageId =
  | "home"
  | "insights"
  | "dictionary"
  | "autocorrect"
  | "snippets"
  | "style"
  | "transforms"
  | "scratchpad"
  | "transcriber"
  | "settings"
  | "profile"
  | "usage";

const ALL_PAGES = [
  { id: "home", label: "tab_home", Icon: IconHome },
  { id: "insights", label: "tool_insights", Icon: IconChart },
  { id: "dictionary", label: "style_dictionary", Icon: IconBook },
  { id: "autocorrect", label: "nav_autocorrect", Icon: IconAutocorrect },
  { id: "snippets", label: "style_snippets", Icon: IconSnippets },
  { id: "style", label: "tab_style", Icon: IconSpark },
  { id: "transforms", label: "tool_commands", Icon: IconRefresh },
  { id: "scratchpad", label: "tool_scratchpad", Icon: IconPen },
  { id: "transcriber", label: "nav_transcriber", Icon: IconWave },
] satisfies { id: PageId; label: TextKey; Icon: () => React.ReactNode }[];
// Typing autocorrect listens to the Windows keyboard; there is no Mac version yet.
const NAV = ALL_PAGES.filter((p) => p.id !== "autocorrect" || !isMac);

export default function Shell({ authUser }: { authUser: AuthUser | null }) {
  const [page, setPage] = useState<PageId>("home");
  const [selectDeleteMode, setSelectDeleteMode] = useState(false);
  const [updateInfo, setUpdateInfo] = useState<UpdateInfo | null>(null);
  const [updating, setUpdating] = useState(false);
  const [updatePct, setUpdatePct] = useState<number | null>(null);
  const [updateError, setUpdateError] = useState("");
  const [plan, setPlan] = useState<PlanStatus | null>(null);
  const [plansOpen, setPlansOpen] = useState(false);
  const [identity, setIdentity] = useState<ProfileIdentity | null>(null);
  const [accountMenu, setAccountMenu] = useState(false);
  const [accountMenuOut, setAccountMenuOut] = useState(false);
  const accountMenuRef = useRef<HTMLDivElement>(null);
  const accountMenuTimer = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (accountMenuTimer.current) window.clearTimeout(accountMenuTimer.current);
    };
  }, []);

  function closeAccountMenu() {
    if (!accountMenu || accountMenuOut) return;
    setAccountMenuOut(true);
    if (accountMenuTimer.current) window.clearTimeout(accountMenuTimer.current);
    accountMenuTimer.current = window.setTimeout(() => {
      setAccountMenu(false);
      setAccountMenuOut(false);
      accountMenuTimer.current = null;
    }, 160);
  }

  function toggleAccountMenu() {
    if (accountMenu && !accountMenuOut) {
      closeAccountMenu();
      return;
    }
    if (accountMenuTimer.current) window.clearTimeout(accountMenuTimer.current);
    setAccountMenuOut(false);
    setAccountMenu(true);
  }

  const [brandHover, setBrandHover] = useState(false);
  // Sidebar selection updates at once; the page itself renders in a transition (Insights takes ~0.4 s).
  const [navSel, setNavSel] = useState<PageId>(page);
  const navRef = useRef<HTMLElement>(null);
  const navPillRef = useRef<HTMLDivElement>(null);

  // One pane of glass glides to the picked row.
  useLayoutEffect(() => {
    const pill = navPillRef.current;
    if (!pill) return;
    const row = navRef.current?.querySelector<HTMLElement>(`[data-nav="${navSel}"]`);
    pill.style.opacity = row ? "1" : "0";
    if (row) pill.style.transform = `translateY(${row.offsetTop}px)`;
  }, [navSel]);

  useEffect(() => {
    const idle = window.setTimeout(() => Object.values(LATER).forEach((load) => void load()), 1_500);
    return () => window.clearTimeout(idle);
  }, []);

  function goToPage(next: PageId) {
    if (next !== "home") setSelectDeleteMode(false);
    closeAccountMenu();
    setNavSel(next);
    startTransition(() => setPage(next));
  }

  function openPlans() {
    setPlansOpen(true);
  }

  useEffect(() => {
    refresh();
    const onPlan = () => {
      void refresh();
    };
    window.addEventListener("maxspeech-plan-changed", onPlan);
    return () => window.removeEventListener("maxspeech-plan-changed", onPlan);
  }, [page]);

  useEffect(() => {
    let cancelled = false;
    const loadIdentity = () => {
      void loadProfileIdentity({
        username: authUser?.username,
        email: authUser?.email,
      }).then((next) => {
        if (!cancelled) setIdentity(next);
      });
    };
    loadIdentity();
    window.addEventListener(PROFILE_CHANGED_EVENT, loadIdentity);
    return () => {
      cancelled = true;
      window.removeEventListener(PROFILE_CHANGED_EVENT, loadIdentity);
    };
  }, [authUser?.email, authUser?.username]);

  useEffect(() => {
    if (!accountMenu || accountMenuOut) return;
    const onDown = (e: MouseEvent) => {
      if (!accountMenuRef.current?.contains(e.target as Node)) {
        closeAccountMenu();
      }
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") closeAccountMenu();
    };
    document.addEventListener("mousedown", onDown);
    window.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      window.removeEventListener("keydown", onKey);
    };
  }, [accountMenu, accountMenuOut]);

  // Refresh stats / plan when the window is focused again.
  useEffect(() => {
    const onVis = () => {
      if (document.visibilityState === "visible") refresh();
    };
    document.addEventListener("visibilitychange", onVis);
    let unlisten: (() => void) | undefined;
    void getCurrentWindow()
      .onFocusChanged(({ payload: focused }) => {
        if (focused) {
          windowReady();
          refresh();
        }
      })
      .then((fn) => {
        unlisten = fn;
      })
      .catch(() => {});
    return () => {
      document.removeEventListener("visibilitychange", onVis);
      unlisten?.();
    };
  }, []);

  useEffect(() => {
    let cancelled = false;
    const run = () => {
      checkForUpdate()
        .then((info) => {
          if (!cancelled) setUpdateInfo(info);
        })
        .catch(() => {});
    };
    const boot = window.setTimeout(run, 12_000);
    // Re-check periodically and when the window becomes visible again.
    const timer = window.setInterval(run, 30 * 60 * 1000);
    const onVis = () => {
      if (document.visibilityState === "visible") run();
    };
    document.addEventListener("visibilitychange", onVis);
    return () => {
      cancelled = true;
      window.clearTimeout(boot);
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, []);

  // Max plan only: two-way history sync with the phone on start, every few minutes and on focus.
  useEffect(() => {
    const sync = () => void syncAllLocalHistoryIfMax();
    const boot = window.setTimeout(sync, 4000);
    const timer = window.setInterval(sync, 3 * 60_000);
    window.addEventListener("focus", sync);
    return () => {
      window.clearTimeout(boot);
      window.clearInterval(timer);
      window.removeEventListener("focus", sync);
    };
  }, []);

  // Max plan only: push new dictations to the dedicated MaxSpeech cloud DB
  useEffect(() => {
    let unlisten: (() => void) | undefined;
    void listen("history-added", () => {
      void syncAllLocalHistoryIfMax(true);
    }).then((fn) => {
      unlisten = fn;
    });
    return () => {
      unlisten?.();
    };
  }, []);

  useEffect(() => {
    let unlistenNav: (() => void) | undefined;
    let unlistenPlans: (() => void) | undefined;
    void listen<string>("navigate-page", (ev) => {
      const next = ev.payload;
      if (
        next === "home" ||
        next === "insights" ||
        next === "dictionary" ||
        next === "autocorrect" ||
        next === "snippets" ||
        next === "style" ||
        next === "transforms" ||
        next === "scratchpad" ||
        next === "transcriber" ||
        next === "settings" ||
        next === "profile" ||
        next === "usage"
      ) {
        goToPage(next);
      }
    }).then((fn) => {
      unlistenNav = fn;
    });
    void listen("open-plans", () => {
      openPlans();
    }).then((fn) => {
      unlistenPlans = fn;
    });
    return () => {
      unlistenNav?.();
      unlistenPlans?.();
    };
  }, []);

  const refresh = useCallback(async () => {
    try {
      setPlan(await invoke<PlanStatus>("get_plan_status"));
    } catch {
      setPlan(null);
    }
  }, []);

  async function applyUpdate() {
    if (updating) return;
    setUpdating(true);
    setUpdatePct(0);
    setUpdateError("");
    try {
      await installAvailableUpdate((pct) => setUpdatePct(pct));
    } catch (e) {
      console.error(e);
      setUpdateError(formatUpdateFailure(e));
      setUpdating(false);
      setUpdatePct(null);
    }
  }

  return (
    <div className="flex h-full bg-[var(--ms-bg)] text-[var(--ms-text)] overflow-hidden flex-col relative">
      <ThemeWipe />
      <AppToast />
      <div className="ms-shell-chrome">
      <PlanModal
        open={plansOpen}
        plan={plan}
        authUser={authUser}
        onClose={() => setPlansOpen(false)}
        onChanged={() => {
          void refresh();
        }}
      />
      <div className="flex flex-1 min-h-0 overflow-hidden">
      <aside className="sidebar">
        <div className="sidebar-drag" data-tauri-drag-region />
        <div
          className={`brand flex items-center gap-2 px-3 pb-4${brandHover ? " is-hover" : ""}`}
          onMouseEnter={() => setBrandHover(true)}
          onMouseLeave={() => setBrandHover(false)}
        >
          <BrandMark size={32} compact playing={brandHover} />
          <div className="brand-word text-sm font-semibold" aria-label="MaxSpeech" dir="ltr">
            {[..."MaxSpeech"].map((ch, i) => (
              <span key={i} aria-hidden style={{ transitionDelay: `${i * 28}ms`, animationDelay: `${i * 45}ms` }}>
                {ch}
              </span>
            ))}
          </div>
        </div>

        <nav ref={navRef} className="sidebar-nav">
          <div ref={navPillRef} className="nav-pill" aria-hidden />
          {NAV.map(({ id, label, Icon }) => (
            <button
              key={id}
              type="button"
              data-nav={id}
              onClick={() => goToPage(id)}
              aria-current={navSel === id ? "page" : undefined}
              className={`nav-item${navSel === id ? " is-active" : ""}`}
            >
              <span className="nav-icon">
                <Icon />
              </span>
              <span className="truncate">{t(label)}</span>
            </button>
          ))}
        </nav>

        <div ref={accountMenuRef} className="account-bar">
          {accountMenu && (
            <AccountMenu plan={plan} activePage={page} leaving={accountMenuOut} onPick={goToPage} />
          )}
          <AccountButton
            identity={identity}
            username={authUser?.username}
            expanded={accountMenu && !accountMenuOut}
            onOpen={toggleAccountMenu}
          />
        </div>
      </aside>

      {/* 34px = the custom title bar, which floats over this column. */}
      <div className="flex-1 min-w-0 mt-[34px] flex flex-col">
      {updateInfo && (
        <div
          role="status"
          className="shrink-0 px-4 py-2.5 flex items-center justify-between gap-3"
          style={{
            background: updateError
              ? "rgba(239,68,68,0.12)"
              : "var(--ms-turquoise-glow)",
            borderBottom: "1px solid var(--ms-hairline)",
          }}
        >
          <div className="min-w-0">
            <div
              className={`text-sm font-medium ${
                updateError
                  ? "text-[var(--ms-error)]"
                  : "text-[var(--ms-turquoise)]"
              }`}
            >
              {updateError
                ? t("update_error")
                : t("about_available", updateInfo.version)}
            </div>
            <div
              className={`text-xs ${
                updateError
                  ? "text-[var(--ms-error)]"
                  : "text-[var(--ms-text-dim)]"
              }`}
            >
              {updateError || t("update_body")}
            </div>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            {updateError ? (
              <button
                type="button"
                onClick={() => void openUpdateWebsite()}
                className="px-3.5 py-1.5 text-xs rounded-full font-semibold text-[var(--ms-text)] hover:text-[var(--ms-hover-fg)] transition-colors"
                style={{ background: "var(--ms-fill-muted)" }}
              >
                {t("open_website")}
              </button>
            ) : null}
            <button
              onClick={applyUpdate}
              disabled={updating}
              className="btn-primary px-3.5 py-1.5 text-xs disabled:opacity-70"
            >
              {updating
                ? updatePct != null && updatePct >= 100
                  ? t("update_restarting")
                  : updatePct != null
                    ? `${updatePct}%`
                    : t("update_restarting")
                : updateError
                  ? t("try_again")
                  : t("update_now")}
            </button>
          </div>
        </div>
      )}
      <main className="flex-1 min-h-0 overflow-y-auto page-enter" key={page}>
        <Suspense
          fallback={
            <div className="flex items-center justify-center p-16">
              <AppleSpinner size={24} />
            </div>
          }
        >
        {page === "home" && (
          <HomePage
            displayName={
              identity?.firstName || authUser?.username
            }
            onNavigate={goToPage}
            onChanged={refresh}
            selectMode={selectDeleteMode}
            onSelectModeChange={setSelectDeleteMode}
          />
        )}
        {page === "insights" && <InsightsPage />}
        {page === "dictionary" && <DictionaryPage />}
        {page === "autocorrect" && <AutocorrectPage />}
        {page === "snippets" && <SnippetsPage />}
        {page === "style" && <StylePage />}
        {page === "transforms" && <TransformsPage />}
        {page === "scratchpad" && <ScratchpadPage />}
        {page === "transcriber" && <TranscriberPage />}
        {page === "settings" && (
          <SettingsPage
            onChanged={refresh}
            onUpdateFound={setUpdateInfo}
            onNavigate={goToPage}
            onEnterSelectDelete={() => setSelectDeleteMode(true)}
          />
        )}
        {page === "profile" && (
          <ProfilePage authUser={authUser} onChanged={refresh} />
        )}
        {page === "usage" && (
          <UsagePage
            authUser={authUser}
            plan={plan}
            onPlanChanged={refresh}
          />
        )}
        </Suspense>
      </main>
      </div>
      </div>
      </div>
    </div>
  );
}

function AccountMenu({
  plan,
  activePage,
  leaving,
  onPick,
}: {
  plan: PlanStatus | null;
  activePage: PageId;
  leaving: boolean;
  onPick: (page: PageId) => void;
}) {
  const pct = plan ? weeklyUsagePct(plan) : null;
  const meter = plan && (plan.weekly_limit != null || plan.daily_seconds_limit != null);
  const item = (page: PageId, icon: React.ReactNode, label: string, extra?: React.ReactNode) => (
    <button
      type="button"
      role="menuitem"
      className={`account-pop-item${activePage === page ? " is-active" : ""}`}
      onClick={() => onPick(page)}
    >
      {icon}
      <span className="truncate">{label}</span>
      {extra}
    </button>
  );

  return (
    <div className={`account-pop${leaving ? " is-out" : ""}`} role="menu" aria-label={t("set_account")}>
      {item(
        "usage",
        <IconChart />,
        t("nav_usage"),
        meter ? (
          <>
            <span className="account-pop-amount" dir="ltr">{pct ?? 0}%</span>
            <span className="account-pop-track">
              <span
                className="account-pop-fill block"
                style={{ width: `${pct ?? 0}%`, background: usageTone(pct, plan.can_dictate) }}
              />
            </span>
          </>
        ) : null,
      )}
      {item("profile", <CircleUser aria-hidden />, t("nav_profile"))}
      {item("settings", <Settings aria-hidden />, t("tab_settings"))}
    </div>
  );
}

function AccountButton({
  identity,
  username,
  expanded,
  onOpen,
}: {
  identity: ProfileIdentity | null;
  username?: string;
  expanded: boolean;
  onOpen: () => void;
}) {
  const first = identity?.firstName ?? "";
  const last = identity?.lastName ?? "";
  const fullName = formatFullName(first, last) || username || t("set_account");
  const avatar = identity?.avatarDataUrl;
  const [avatarBroken, setAvatarBroken] = useState(false);

  return (
    <button
      type="button"
      onClick={onOpen}
      className="nav-item nav-item--account"
      aria-expanded={expanded}
      aria-haspopup="menu"
      aria-label={t("account_menu")}
    >
      {avatar && !avatarBroken ? (
        <img
          src={avatar}
          alt=""
          className="w-7 h-7 rounded-full object-cover shrink-0"
          onError={() => setAvatarBroken(true)}
        />
      ) : (
        <span className="account-initials">{profileInitials(first || fullName, last)}</span>
      )}
      <span className="flex-1 truncate">{fullName}</span>
      <ChevronsUpDown size={16} className="shrink-0 text-[var(--ms-text-dim)]" aria-hidden />
    </button>
  );
}

export function formatHotkey(raw: string) {
  return formatHotkeyOs(raw);
}

function iconProps() {
  return {
    width: 20,
    height: 20,
    viewBox: "0 0 24 24",
    fill: "none",
    stroke: "currentColor",
    strokeWidth: 2,
    strokeLinecap: "round" as const,
    strokeLinejoin: "round" as const,
  };
}

function IconHome() {
  return (
    <svg {...iconProps()} className="ico ico-home">
      <path className="ico-home-roof" d="M3 10.5 12 3l9 7.5" />
      <path d="M5 9v11a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V9" />
      <path className="ico-home-door" d="M9.5 22v-6.5h5V22" />
    </svg>
  );
}

function IconChart() {
  return (
    <svg {...iconProps()} className="ico ico-chart">
      <line className="ico-bar ico-bar-1" x1="6" x2="6" y1="20" y2="14" />
      <line className="ico-bar ico-bar-2" x1="12" x2="12" y1="20" y2="4" />
      <line className="ico-bar ico-bar-3" x1="18" x2="18" y1="20" y2="10" />
    </svg>
  );
}

function IconBook() {
  return (
    <svg {...iconProps()} className="ico ico-book">
      <g className="ico-book-body">
        <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
        <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
      </g>
      <path className="ico-book-mark" d="M15 2v6l-1.75-1.25L11.5 8V2" />
    </svg>
  );
}

function IconAutocorrect() {
  return (
    <svg {...iconProps()} className="ico ico-autocorrect">
      <path className="ico-ac-line ico-ac-1" d="M4 7h16" />
      <path className="ico-ac-line ico-ac-2" d="M4 12h9" />
      <path className="ico-ac-line ico-ac-3" d="M4 17h6" />
      <path className="ico-ac-check" pathLength={1} d="m15 17 2.5 2.5L22 14" />
    </svg>
  );
}

function IconSnippets() {
  return (
    <svg {...iconProps()} className="ico ico-snippets">
      <path className="ico-snip-line ico-snip-1" d="M8 6h13" />
      <path className="ico-snip-line ico-snip-2" d="M8 12h13" />
      <path className="ico-snip-line ico-snip-3" d="M8 18h13" />
      <path className="ico-snip-dot ico-snip-1" d="M3 6h.01" />
      <path className="ico-snip-dot ico-snip-2" d="M3 12h.01" />
      <path className="ico-snip-dot ico-snip-3" d="M3 18h.01" />
    </svg>
  );
}

function IconSpark() {
  return (
    <svg {...iconProps()} className="ico ico-spark">
      <path className="ico-spark-star" d="m12 3-1.9 5.8a2 2 0 0 1-1.3 1.3L3 12l5.8 1.9a2 2 0 0 1 1.3 1.3L12 21l1.9-5.8a2 2 0 0 1 1.3-1.3L21 12l-5.8-1.9a2 2 0 0 1-1.3-1.3z" />
      <path className="ico-spark-mini ico-spark-mini-1" d="M20 2.5v3M18.5 4h3" />
      <path className="ico-spark-mini ico-spark-mini-2" d="M4 18.5v2.5M2.75 19.75h2.5" />
    </svg>
  );
}

function IconRefresh() {
  return (
    <svg {...iconProps()} className="ico ico-refresh">
      <path d="M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8" />
      <path d="M21 3v5h-5" />
      <path d="M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16" />
      <path d="M8 16H3v5" />
    </svg>
  );
}

function IconPen() {
  return (
    <svg {...iconProps()} className="ico ico-pad">
      <path d="M15.5 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V8.5L15.5 3z" />
      <polyline className="ico-pad-fold" points="14 3 14 8 19 8" />
      <line className="ico-pad-line ico-pad-1" pathLength={1} x1="8" x2="16" y1="13" y2="13" />
      <line className="ico-pad-line ico-pad-2" pathLength={1} x1="8" x2="12" y1="17" y2="17" />
    </svg>
  );
}

function IconWave() {
  return (
    <svg {...iconProps()} className="ico ico-wave">
      <path className="ico-eq ico-eq-1" d="M2 10v4" />
      <path className="ico-eq ico-eq-2" d="M6 6v12" />
      <path className="ico-eq ico-eq-3" d="M10 3v18" />
      <path className="ico-eq ico-eq-4" d="M14 8v8" />
      <path className="ico-eq ico-eq-5" d="M18 5v14" />
      <path className="ico-eq ico-eq-6" d="M22 10v4" />
    </svg>
  );
}
