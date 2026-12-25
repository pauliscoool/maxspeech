import { useEffect, useState, type ReactNode } from "react";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { t } from "../lib/i18n";
import { isMac } from "../lib/platform";

type Win = ReturnType<typeof getCurrentWindow>;

function currentWindow(): Win | null {
  try {
    return getCurrentWindow();
  } catch {
    return null;
  }
}

/** Custom window chrome: this draws the drag strip and the window buttons (macOS keeps its own three). */
export function TitleBar() {
  const [win] = useState(currentWindow);
  const [maximized, setMaximized] = useState(false);
  const [focused, setFocused] = useState(true);
  const [busy, setBusy] = useState(false);

  // Keep the loop on for at least one full pass so a fast refresh is still visible.
  useEffect(() => {
    let hold: number | undefined;
    const onBusy = (e: Event) => {
      if ((e as CustomEvent<boolean>).detail) {
        window.clearTimeout(hold);
        setBusy(true);
      } else {
        hold = window.setTimeout(() => setBusy(false), 1600);
      }
    };
    window.addEventListener("ms-busy", onBusy);
    return () => {
      window.removeEventListener("ms-busy", onBusy);
      window.clearTimeout(hold);
    };
  }, []);

  useEffect(() => {
    if (!win) return;
    let alive = true;
    const unlisten: Array<() => void> = [];
    const sync = () => void win.isMaximized().then((m) => alive && setMaximized(m)).catch(() => {});
    sync();
    void win.onResized(sync).then((fn) => (alive ? unlisten.push(fn) : fn()));
    void win.onFocusChanged((e) => alive && setFocused(e.payload)).then((fn) => (alive ? unlisten.push(fn) : fn()));
    return () => {
      alive = false;
      unlisten.forEach((fn) => fn());
    };
  }, [win]);

  if (!win) return null;

  return (
    <header className={`titlebar${focused ? "" : " is-blurred"}${maximized ? " is-max" : ""}${busy ? " is-busy" : ""}`}>
      <div className="titlebar-drag" data-tauri-drag-region />
      {isMac ? null : (
        <div className="titlebar-controls">
          <CtlButton label={t("win_minimize")} kind="min" onClick={() => void win.minimize()}>
            <svg viewBox="0 0 10 10" aria-hidden>
              <path className="ctl-min-line" d="M1.5 5.5h7" />
            </svg>
          </CtlButton>
          <CtlButton
            label={t(maximized ? "win_restore" : "win_maximize")}
            kind="max"
            onClick={() => void win.toggleMaximize()}
          >
            <svg viewBox="0 0 10 10" aria-hidden className={maximized ? "ctl-restored" : ""}>
              <rect className="ctl-max-box" x="1.6" y="1.6" width="6.8" height="6.8" rx="1.4" />
              <path className="ctl-max-back" d="M3.6 1.6h3.2a1.6 1.6 0 0 1 1.6 1.6v3.2" />
            </svg>
          </CtlButton>
          <CtlButton label={t("close")} kind="close" onClick={() => void win.close()}>
            <svg viewBox="0 0 10 10" aria-hidden>
              <path className="ctl-x" d="M2 2l6 6M8 2L2 8" />
            </svg>
          </CtlButton>
        </div>
      )}
    </header>
  );
}

function CtlButton({
  label,
  kind,
  onClick,
  children,
}: {
  label: string;
  kind: "min" | "max" | "close";
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <button type="button" className={`ctl ctl-${kind}`} aria-label={label} title={label} onClick={onClick}>
      {children}
    </button>
  );
}

/** Title bar on top, the app below. Stays outside the error boundary so the window can always be closed. */
export default function WindowFrame({ children }: { children: ReactNode }) {
  return (
    <div className="window-frame">
      <TitleBar />
      <div className="window-frame-body">{children}</div>
    </div>
  );
}
