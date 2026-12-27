import { useState, useEffect } from "react";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import Shell from "./windows/Shell";
import Onboarding from "./windows/Onboarding";
import AuthPanel from "./components/AuthPanel";
import ErrorBoundary from "./components/ErrorBoundary";
import AppleSpinner from "./components/AppleSpinner";
import WindowFrame from "./components/TitleBar";
import { loadAndApplyTheme } from "./lib/theme";
import { getSessionUser, onAuthChange, savedLocalUser, type AuthUser } from "./lib/auth";
import { pullCloudSettings } from "./lib/cloudSync";
import { useLanguage } from "./lib/i18n";
import { windowReady } from "./lib/windowReady";

/** Keep Rust hotkey gate in sync with the login screen. */
async function syncDictationAuth(user: AuthUser | null) {
  try {
    const { lockDictation, unlockDictation } = await import("./lib/auth");
    if (user) await unlockDictation(user.email);
    else await lockDictation();
  } catch {
    /* ignore outside Tauri */
  }
}

type View = "shell" | "onboarding";

function initialView(): View {
  try {
    const label = getCurrentWindow().label;
    if (label === "onboarding") return "onboarding";
  } catch {
    // Browser/dev without Tauri
  }
  return "shell";
}

export default function App() {
  useLanguage();
  // The main window has no native title bar; onboarding keeps its own.
  const inner = <AppInner />;
  return initialView() === "shell" ? <WindowFrame>{inner}</WindowFrame> : inner;
}

function AppInner() {
  const [view, setView] = useState<View>(initialView);
  // The on-device account is known at once: the first paint is the app, not a spinner.
  const [authUser, setAuthUser] = useState<AuthUser | null>(savedLocalUser);
  const [authReady, setAuthReady] = useState(authUser != null);

  useEffect(() => {
    let label = "";
    try {
      label = getCurrentWindow().label;
    } catch {
      setAuthReady(true);
      return;
    }
    if (label === "onboarding") {
      document.documentElement.setAttribute("data-window", "onboarding");
      setView("onboarding");
    } else {
      document.documentElement.setAttribute("data-window", "shell");
      setView("shell");
    }
    // Opaque black — prevents WebView2 white flash / blank strip under DWM.
    const opaque = [0, 0, 0, 255] as [number, number, number, number];
    void getCurrentWindow()
      .setBackgroundColor(opaque)
      .catch(() => {});
    void getCurrentWebview()
      .setBackgroundColor(opaque)
      .catch(() => {});
    void loadAndApplyTheme();

    let cancelled = false;
    void (async () => {
      try {
        const user = await getSessionUser();
        if (cancelled) return;
        setAuthUser(user);
        setAuthReady(true);
        await syncDictationAuth(user);
        if (user && !user.local) {
          await pullCloudSettings().catch(() => {});
        }
      } catch {
        if (!cancelled) {
          setAuthUser(null);
          setAuthReady(true);
          void syncDictationAuth(null);
        }
      }
    })();

    const unsub = onAuthChange((u) => {
      setAuthUser(u);
      setAuthReady(true);
      void (async () => {
        await syncDictationAuth(u);
        if (u && !u.local) await pullCloudSettings().catch(() => {});
      })();
    });
    return () => {
      cancelled = true;
      unsub();
    };
  }, []);

  // Home reports itself once it has loaded.
  useEffect(() => {
    if (authReady && (!authUser || view === "onboarding")) windowReady();
  }, [authReady, authUser, view]);

  if (!authReady) {
    return (
      <div className="flex h-full flex-col items-center justify-center gap-3 bg-[var(--ms-bg)]">
        <AppleSpinner size={28} />
      </div>
    );
  }

  // Shell requires a signed-in account (onboarding handles its own account step)
  if (view === "shell" && !authUser) {
    return (
      <div className="flex items-center justify-center h-full bg-[var(--ms-bg)] text-[var(--ms-text)] relative overflow-hidden">
        <div className="relative z-10 p-8 w-full flex justify-center page-enter">
          <AuthPanel
            onAuthed={(u) => {
              setAuthUser(u);
              void pullCloudSettings();
            }}
          />
        </div>
      </div>
    );
  }

  if (view === "onboarding") {
    return (
      <ErrorBoundary>
        <Onboarding signedIn={!!authUser} />
      </ErrorBoundary>
    );
  }
  return (
    <ErrorBoundary>
      <Shell authUser={authUser} />
    </ErrorBoundary>
  );
}
