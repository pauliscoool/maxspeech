import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWindow } from "@tauri-apps/api/window";
import type { PageId } from "../Shell";
import { friendlyAppName } from "../../lib/appNames";
import { locale, rich, t } from "../../lib/i18n";
import { windowReady } from "../../lib/windowReady";
import ConfirmModal from "../../components/ConfirmModal";
import AppleSpinner from "../../components/AppleSpinner";

interface HistoryEntry {
  id: number;
  text: string;
  app_name: string;
  created_at: string;
  recording_path?: string | null;
  can_remake?: boolean;
  /** "failed" = transcription produced nothing; Retry re-runs it from the saved audio. */
  status?: string | null;
}

type BtnState = "idle" | "loading" | "ok";

const PAGE_SIZE = 10;
const RELOAD_DEBOUNCE_MS = 200;
const LOADING_TIMEOUT_MS = 8000;

export default function HomePage({
  displayName,
  onNavigate,
  onChanged,
  selectMode = false,
  onSelectModeChange,
}: {
  displayName?: string | null;
  onNavigate: (p: PageId) => void;
  onChanged: () => void;
  selectMode?: boolean;
  onSelectModeChange?: (on: boolean) => void;
}) {
  const [name, setName] = useState(displayName || "…");
  const [entries, setEntries] = useState<HistoryEntry[]>([]);
  const [search, setSearch] = useState("");
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [copyState, setCopyState] = useState<Record<number, BtnState>>({});
  const [remakeState, setRemakeState] = useState<Record<number, BtnState>>({});
  const [editingId, setEditingId] = useState<number | null>(null);
  const [editDraft, setEditDraft] = useState("");
  const [editSaving, setEditSaving] = useState(false);
  const [deleteId, setDeleteId] = useState<number | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [bulkConfirm, setBulkConfirm] = useState(false);
  const [selectAsk, setSelectAsk] = useState(false);
  const [searchOpen, setSearchOpen] = useState(false);
  const searchInputRef = useRef<HTMLInputElement>(null);
  const [bulkBusy, setBulkBusy] = useState(false);
  const [stats, setStats] = useState<{
    total_words: number;
    total_entries: number;
    days_active: number;
    avg_wpm: number;
  } | null>(null);
  const loadGen = useRef(0);
  const sentinelRef = useRef<HTMLDivElement | null>(null);
  const loadingMoreRef = useRef(false);
  const hasMoreRef = useRef(false);
  const entriesLenRef = useRef(0);
  const searchRef = useRef(search);
  const onChangedRef = useRef(onChanged);
  const reloadTimerRef = useRef<number | null>(null);
  const loadingTimeoutRef = useRef<number | null>(null);

  searchRef.current = search;
  onChangedRef.current = onChanged;

  useEffect(() => {
    if (displayName) {
      setName(displayName);
      return;
    }
    invoke<string>("get_user_name").then(setName).catch(() => {});
  }, [displayName]);

  const clearLoadingTimeout = useCallback(() => {
    if (loadingTimeoutRef.current != null) {
      window.clearTimeout(loadingTimeoutRef.current);
      loadingTimeoutRef.current = null;
    }
  }, []);

  const loadPage = useCallback(async (offset: number, replace: boolean) => {
    const gen = ++loadGen.current;
    if (replace) {
      setLoading(true);
      loadingMoreRef.current = false;
      setLoadingMore(false);
      clearLoadingTimeout();
      loadingTimeoutRef.current = window.setTimeout(() => {
        if (gen === loadGen.current) {
          setLoading(false);
          loadingMoreRef.current = false;
          setLoadingMore(false);
        }
      }, LOADING_TIMEOUT_MS);
    } else {
      if (loadingMoreRef.current || !hasMoreRef.current) return;
      loadingMoreRef.current = true;
      setLoadingMore(true);
    }
    try {
      const rows = await invoke<HistoryEntry[]>("get_history", {
        search: searchRef.current,
        limit: PAGE_SIZE,
        offset,
      });
      if (gen !== loadGen.current) return;
      setEntries((prev) => {
        const next = replace ? rows : [...prev, ...rows.filter((r) => !prev.some((p) => p.id === r.id))];
        entriesLenRef.current = next.length;
        return next;
      });
      const more = rows.length >= PAGE_SIZE;
      hasMoreRef.current = more;
      setHasMore(more);
    } catch {
      if (gen !== loadGen.current) return;
      if (replace) {
        setEntries([]);
        entriesLenRef.current = 0;
      }
      hasMoreRef.current = false;
      setHasMore(false);
    } finally {
      if (gen === loadGen.current) {
        clearLoadingTimeout();
        setLoading(false);
        loadingMoreRef.current = false;
        setLoadingMore(false);
      }
    }
  }, [clearLoadingTimeout]);

  const reloadHistory = useCallback(
    (immediate = false) => {
      const run = () => {
        void loadPage(0, true);
        invoke<{
          total_words: number;
          total_entries: number;
          days_active: number;
          avg_wpm: number;
        }>("get_stats")
          .then(setStats)
          .catch(() => {});
      };
      if (reloadTimerRef.current != null) {
        window.clearTimeout(reloadTimerRef.current);
        reloadTimerRef.current = null;
      }
      if (immediate) {
        run();
        return;
      }
      reloadTimerRef.current = window.setTimeout(run, RELOAD_DEBOUNCE_MS);
    },
    [loadPage],
  );

  const loadMore = useCallback(() => {
    void loadPage(entriesLenRef.current, false);
  }, [loadPage]);

  // Search changes: debounced reload only (listeners live in a stable effect).
  useEffect(() => {
    reloadHistory();
  }, [search, reloadHistory]);

  // Refresh when returning to the app / this page so new dictations show up.
  useEffect(() => {
    const schedule = () => reloadHistory();
    const onFocus = () => schedule();
    const onVis = () => {
      if (document.visibilityState === "visible") schedule();
    };
    window.addEventListener("focus", onFocus);
    document.addEventListener("visibilitychange", onVis);

    let unlistenFocus: (() => void) | undefined;
    let unlistenHistory: (() => void) | undefined;
    let unlistenFailed: (() => void) | undefined;
    let unlistenUpdated: (() => void) | undefined;
    void getCurrentWindow()
      .onFocusChanged(({ payload: focused }) => {
        if (focused) {
          schedule();
          onChangedRef.current();
        }
      })
      .then((fn) => {
        unlistenFocus = fn;
      })
      .catch(() => {});
    void listen("history-added", () => {
      schedule();
      onChangedRef.current();
    }).then((fn) => {
      unlistenHistory = fn;
    });
    void listen("history-failed", () => {
      schedule();
      onChangedRef.current();
    }).then((fn) => {
      unlistenFailed = fn;
    });
    void listen("history-updated", () => {
      schedule();
      onChangedRef.current();
    }).then((fn) => {
      unlistenUpdated = fn;
    });

    // Immediate refresh on mount (e.g. navigating back to Home).
    reloadHistory(true);

    return () => {
      window.removeEventListener("focus", onFocus);
      document.removeEventListener("visibilitychange", onVis);
      unlistenFocus?.();
      unlistenHistory?.();
      unlistenFailed?.();
      unlistenUpdated?.();
      if (reloadTimerRef.current != null) {
        window.clearTimeout(reloadTimerRef.current);
        reloadTimerRef.current = null;
      }
      clearLoadingTimeout();
    };
  }, [reloadHistory, clearLoadingTimeout]);

  // Load the next page when the bottom sentinel scrolls into view.
  useEffect(() => {
    const el = sentinelRef.current;
    if (!el || !hasMore) return;
    let root: Element | null = el.parentElement;
    while (root) {
      const { overflowY } = getComputedStyle(root);
      if (overflowY === "auto" || overflowY === "scroll") break;
      root = root.parentElement;
    }
    const observer = new IntersectionObserver(
      (items) => {
        if (items.some((i) => i.isIntersecting)) loadMore();
      },
      { root, rootMargin: "160px 0px", threshold: 0 },
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [hasMore, entries.length]);

  useEffect(() => {
    if (!selectMode) {
      setSelected(new Set());
      setBulkConfirm(false);
    }
  }, [selectMode]);

  useEffect(() => {
    if (!loading) windowReady();
  }, [loading]);

  const grouped = useMemo(() => groupByDate(entries), [entries]);

  async function copyText(id: number, text: string) {
    if (copyState[id] === "loading") return;
    setCopyState((s) => ({ ...s, [id]: "loading" }));
    const started = Date.now();
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      // ignore
    }
    const wait = Math.max(0, 120 - (Date.now() - started));
    await new Promise((r) => setTimeout(r, wait));
    setCopyState((s) => ({ ...s, [id]: "ok" }));
    setTimeout(() => {
      setCopyState((s) => ({ ...s, [id]: "idle" }));
    }, 700);
  }

  async function confirmDelete() {
    if (deleteId == null) return;
    setDeleting(true);
    try {
      await invoke("delete_history", { id: deleteId });
      setEntries((prev) => {
        const next = prev.filter((e) => e.id !== deleteId);
        entriesLenRef.current = next.length;
        return next;
      });
      onChanged();
      setDeleteId(null);
    } catch (e) {
      console.error(e);
    } finally {
      setDeleting(false);
    }
  }

  async function remake(id: number) {
    if (remakeState[id] === "loading") return;
    // Blur so Space/key inject can't scroll the history list.
    if (document.activeElement instanceof HTMLElement) {
      document.activeElement.blur();
    }
    setRemakeState((s) => ({ ...s, [id]: "loading" }));
    try {
      const text = await invoke<string>("remake_dictation", { id });
      setEntries((prev) =>
        prev.map((e) => (e.id === id ? { ...e, text, status: null } : e)),
      );
      onChanged();
      setRemakeState((s) => ({ ...s, [id]: "ok" }));
      setTimeout(() => {
        setRemakeState((s) => ({ ...s, [id]: "idle" }));
      }, 900);
    } catch (e) {
      console.error(e);
      setRemakeState((s) => ({ ...s, [id]: "idle" }));
    }
  }

  function beginEdit(entry: HistoryEntry) {
    if (selectMode) return;
    setEditingId(entry.id);
    setEditDraft(entry.text);
  }

  async function saveEdit() {
    if (editingId == null || editSaving) return;
    const id = editingId;
    const draft = editDraft.trim();
    if (!draft) {
      setEditingId(null);
      return;
    }
    setEditSaving(true);
    try {
      const saved = await invoke<string>("update_history_text", { id, text: draft });
      setEntries((prev) =>
        prev.map((e) => (e.id === id ? { ...e, text: saved } : e)),
      );
      setEditingId(null);
      onChanged();
    } catch (e) {
      console.error(e);
    } finally {
      setEditSaving(false);
    }
  }

  function toggleSelect(id: number) {
    setSelected((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function selectAllVisible() {
    const allSelected =
      entries.length > 0 && entries.every((e) => selected.has(e.id));
    if (allSelected) {
      setSelected(new Set());
      return;
    }
    setSelected(new Set(entries.map((e) => e.id)));
  }

  async function confirmBulkDelete() {
    if (selected.size === 0) return;
    setBulkBusy(true);
    try {
      const ids = Array.from(selected);
      await invoke("delete_history_many", { ids });
      setEntries((prev) => {
        const next = prev.filter((e) => !selected.has(e.id));
        entriesLenRef.current = next.length;
        return next;
      });
      setSelected(new Set());
      setBulkConfirm(false);
      onSelectModeChange?.(false);
      onChanged();
    } catch (e) {
      console.error(e);
    } finally {
      setBulkBusy(false);
    }
  }

  return (
    <div className="page-shell home-page space-y-5">
      <div className="home-layout">
      <div className="home-main space-y-5">
      <h1 className="page-title">
        {rich("home_welcome", <span className="accent-gradient-text">{name}</span>)}
      </h1>

      <div className="relative overflow-hidden rounded-2xl bg-[var(--ms-surface)]">
        <div className="relative p-4 sm:p-5 space-y-3">
          <p className="text-sm text-[var(--ms-text-soft)] leading-relaxed">
            {t("home_intro")}
          </p>
          <div className="flex flex-wrap items-center gap-2.5">
            <button
              onClick={() => onNavigate("transforms")}
              className="btn-primary px-4 py-2 text-xs"
            >
              {t("home_commands")}
            </button>
            <button
              onClick={() => onNavigate("settings")}
              className="text-xs text-[var(--ms-text-dim)] hover:text-[var(--ms-turquoise)] transition-colors px-1"
            >
              {t("home_hotkey")}
            </button>
          </div>
        </div>
      </div>

      <div className="flex items-center gap-3">
        <span className="text-[11px] tracking-wider text-[var(--ms-text-dim)] uppercase shrink-0">
          {t(selectMode ? "home_select_delete" : "home_activity")}
        </span>
        <div className="h-px flex-1" style={{ background: "var(--ms-hairline)" }} />
        {selectMode ? (
          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={() => onSelectModeChange?.(false)}
              className="text-[11px] px-2.5 py-1 rounded-full text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors"
              style={{ background: "var(--ms-fill-muted)" }}
            >
              {t("cancel")}
            </button>
            <button
              type="button"
              disabled={entries.length === 0}
              onClick={selectAllVisible}
              className="text-[11px] px-2.5 py-1 rounded-full text-[var(--ms-text-dim)] hover:text-[var(--ms-hover-fg)] transition-colors disabled:opacity-40"
              style={{ background: "var(--ms-fill-muted)" }}
            >
              {entries.length > 0 && entries.every((e) => selected.has(e.id))
                ? t("home_select_none")
                : t("home_select_all")}
            </button>
            <button
              type="button"
              disabled={selected.size === 0}
              onClick={() => setBulkConfirm(true)}
              className="text-[11px] px-2.5 py-1 rounded-full font-semibold bg-[var(--ms-error)] text-white disabled:opacity-40 transition-opacity"
            >
              {t("home_delete_n", selected.size)}
            </button>
          </div>
        ) : (
          <div className="flex items-center gap-2 shrink-0">
            <div className={`act-search${searchOpen || search ? " is-open" : ""}`}>
              <button
                type="button"
                className="act-search-btn"
                aria-label={t("search")}
                onClick={() => {
                  setSearchOpen(true);
                  searchInputRef.current?.focus();
                }}
              >
                <svg viewBox="0 0 24 24" aria-hidden>
                  <circle className="act-lens" cx="10.5" cy="10.5" r="6" />
                  <path className="act-handle" d="M15 15l5 5" />
                </svg>
              </button>
              <input
                ref={searchInputRef}
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                onFocus={() => setSearchOpen(true)}
                onBlur={() => setSearchOpen(false)}
                placeholder={t("home_search_hint")}
                tabIndex={searchOpen || search ? 0 : -1}
              />
            </div>
            <button
              type="button"
              className="act-select"
              aria-label={t("home_ask_title")}
              onClick={() => setSelectAsk(true)}
            >
              <svg viewBox="0 0 24 24" aria-hidden>
                <rect className="act-box" x="3.5" y="3.5" width="17" height="17" rx="4.5" />
                <path className="act-tick" d="M8 12.5l3 3 5-6" />
              </svg>
              <span className="act-select-label">{t("select")}</span>
            </button>
          </div>
        )}
      </div>

      {loading && entries.length === 0 ? (
        <div className="surface-card p-8 flex items-center justify-center">
          <AppleSpinner size={24} />
        </div>
      ) : entries.length === 0 ? (
        <div className="surface-card p-8 text-center space-y-2">
          <p className="text-sm text-[var(--ms-text)]">{t("home_empty_title")}</p>
          <p className="text-xs text-[var(--ms-text-dim)]">
            {t("home_empty_body")}
          </p>
        </div>
      ) : (
        <div className="space-y-5">
          {Object.entries(grouped).map(([date, items]) => (
            <section key={date} className="space-y-2.5">
              <div className="flex items-center gap-3">
                <span className="text-[11px] tracking-wider text-[var(--ms-text-dim)] uppercase shrink-0">
                  {date}
                </span>
                <div className="h-px flex-1" style={{ background: "var(--ms-hairline)" }} />
              </div>
              {items.map((entry) => {
                const cState = copyState[entry.id] ?? "idle";
                const rState = remakeState[entry.id] ?? "idle";
                const isSelected = selected.has(entry.id);
                const failed = entry.status === "failed";
                return (
                  <article
                    key={entry.id}
                    className={`surface-card p-3.5 sm:p-4 group ${
                      failed ? "ring-1 ring-[var(--ms-error)]/40" : ""
                    } ${
                      selectMode ? "cursor-pointer hover:brightness-[1.03]" : ""
                    } ${
                      selectMode && isSelected
                        ? "ring-1 ring-[var(--ms-error)]/50 bg-[var(--ms-error)]/5"
                        : ""
                    }`}
                    role={selectMode ? "button" : undefined}
                    aria-pressed={selectMode ? isSelected : undefined}
                    aria-label={
                      selectMode
                        ? `${t("select")}: ${formatTime(entry.created_at)}`
                        : undefined
                    }
                    tabIndex={selectMode ? 0 : undefined}
                    onClick={selectMode ? () => toggleSelect(entry.id) : undefined}
                    onKeyDown={
                      selectMode
                        ? (e) => {
                            if (e.key === " " || e.key === "Enter") {
                              e.preventDefault();
                              toggleSelect(entry.id);
                            }
                          }
                        : undefined
                    }
                  >
                    <div className="flex flex-col gap-2.5">
                      <div className="flex items-start justify-between gap-2">
                        <div className="flex items-start gap-2.5 min-w-0">
                          {selectMode && (
                            <input
                              type="checkbox"
                              checked={isSelected}
                              readOnly
                              tabIndex={-1}
                              className="mt-0.5 accent-[var(--ms-error)] shrink-0 pointer-events-none"
                              aria-hidden
                            />
                          )}
                          <div className="text-[11px] text-[var(--ms-text-dim)] min-w-0">
                            {failed && (
                              <span
                                className="me-2 px-1.5 py-0.5 rounded-full text-[10px] font-semibold"
                                style={{
                                  background: "rgba(239, 68, 68, 0.15)",
                                  color: "var(--ms-error)",
                                }}
                              >
                                {t("home_failed")}
                              </span>
                            )}
                            {formatTime(entry.created_at)}
                            {entry.app_name ? (
                              <>
                                {" · "}
                                <span className="text-[var(--ms-turquoise)]">
                                  {friendlyAppName(entry.app_name)}
                                </span>
                              </>
                            ) : null}
                          </div>
                        </div>
                        {!selectMode && (
                          <div
                            className={`flex gap-1 shrink-0 transition-opacity ${
                              cState !== "idle" || rState !== "idle" || failed
                                ? "opacity-100"
                                : "opacity-0 pointer-events-none group-hover:opacity-100 group-hover:pointer-events-auto"
                            }`}
                          >
                            <IconBtn
                              label={t(cState === "ok" ? "copied" : "copy")}
                              state={cState}
                              onClick={() => copyText(entry.id, entry.text)}
                            />
                            {entry.can_remake ? (
                              <IconBtn
                                label={
                                  rState === "loading"
                                    ? "…"
                                    : rState === "ok"
                                      ? t("copied")
                                      : t(failed ? "retry" : "home_retranscribe")
                                }
                                state={rState}
                                onClick={() => remake(entry.id)}
                                title={t("home_retranscribe_sub")}
                              />
                            ) : null}
                            <IconBtn
                              label={t("edit")}
                              onClick={() => beginEdit(entry)}
                              title={t("home_edit_sub")}
                            />
                            <IconBtn
                              label={t("delete")}
                              onClick={() => setDeleteId(entry.id)}
                              danger
                            />
                          </div>
                        )}
                      </div>
                      {editingId === entry.id ? (
                        <div className="space-y-2">
                          <textarea
                            value={editDraft}
                            onChange={(e) => setEditDraft(e.target.value)}
                            rows={3}
                            dir="auto"
                            className="input-field w-full px-3 py-2 text-sm leading-relaxed resize-y min-h-[4.5rem]"
                            autoFocus
                            onKeyDown={(e) => {
                              if (e.key === "Escape") {
                                e.preventDefault();
                                setEditingId(null);
                              } else if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                                e.preventDefault();
                                void saveEdit();
                              }
                            }}
                          />
                          <div className="flex items-center justify-between gap-2">
                            <p className="text-[10px] text-[var(--ms-text-dim)]">
                              {t("home_edit_sub")}
                            </p>
                            <div className="flex gap-1.5 shrink-0">
                              <button
                                type="button"
                                className="px-2.5 py-1 text-[11px] rounded-full text-[var(--ms-text-dim)]"
                                style={{ background: "var(--ms-fill-muted)" }}
                                disabled={editSaving}
                                onClick={() => setEditingId(null)}
                              >
                                {t("cancel")}
                              </button>
                              <button
                                type="button"
                                className="btn-primary px-2.5 py-1 text-[11px]"
                                disabled={editSaving || !editDraft.trim()}
                                onClick={() => void saveEdit()}
                              >
                                {t(editSaving ? "saving" : "save")}
                              </button>
                            </div>
                          </div>
                        </div>
                      ) : (
                        <p
                          dir="auto"
                          className={`text-sm leading-relaxed whitespace-pre-wrap break-words ${
                            failed
                              ? "text-[var(--ms-text-dim)] italic"
                              : "text-[var(--ms-text-soft)]"
                          }`}
                          onDoubleClick={
                            selectMode ? undefined : () => beginEdit(entry)
                          }
                          title={selectMode ? undefined : t("home_edit_hint")}
                        >
                          {entry.text}
                        </p>
                      )}
                    </div>
                  </article>
                );
              })}
            </section>
          ))}
          <div ref={sentinelRef} className="h-4" aria-hidden />
          {loadingMore ? (
            <p className="text-center text-[11px] text-[var(--ms-text-dim)] pb-2">{t("loading")}</p>
          ) : null}
        </div>
      )}
      </div>

      <aside className="home-rail" aria-label={t("tool_insights")}>
        <HomeStat
          title={t("insights_words")}
          value={stats ? formatHomeStat(stats.total_words) : "—"}
          hint={t("insights_words_hint")}
          accent="teal"
        />
        <HomeStat
          title={t("insights_count")}
          value={stats ? String(stats.total_entries) : "—"}
          hint={t("insights_count_hint")}
          accent="orange"
        />
        <HomeStat
          title={t("insights_days")}
          value={stats ? String(stats.days_active) : "—"}
          hint={t("insights_days_hint")}
          accent="teal"
        />
        <HomeStat
          title={t("stat_wpm")}
          value={stats && stats.avg_wpm > 0 ? String(stats.avg_wpm) : "—"}
          hint={t("stat_wpm_hint")}
          accent="orange"
        />
      </aside>
      </div>

      <ConfirmModal
        open={deleteId != null}
        title={t("home_delete_title")}
        description={t("home_no_undo")}
        confirmLabel={t("delete")}
        destructive
        busy={deleting}
        onCancel={() => {
          if (!deleting) setDeleteId(null);
        }}
        onConfirm={confirmDelete}
      />

      <ConfirmModal
        open={selectAsk}
        title={t("home_ask_title")}
        description={t("home_ask_body")}
        confirmLabel={t("home_ask_start")}
        onConfirm={() => {
          setSelectAsk(false);
          onSelectModeChange?.(true);
        }}
        onCancel={() => setSelectAsk(false)}
      />
      <ConfirmModal
        open={bulkConfirm}
        title={t("home_bulk_title", selected.size)}
        description={t("home_no_undo")}
        confirmLabel={t("delete")}
        destructive
        busy={bulkBusy}
        onCancel={() => {
          if (!bulkBusy) setBulkConfirm(false);
        }}
        onConfirm={confirmBulkDelete}
      />
    </div>
  );
}

function HomeStat({
  title,
  value,
  hint,
  accent,
}: {
  title: string;
  value: string;
  hint: string;
  accent: "teal" | "orange";
}) {
  return (
    <div className="home-stat">
      <div className="home-stat-label">{title}</div>
      <div className={`home-stat-value ${accent === "orange" ? "is-orange" : "is-teal"}`}>
        {value}
      </div>
      <div className="home-stat-hint">{hint}</div>
    </div>
  );
}

function formatHomeStat(n: number) {
  return n.toLocaleString(locale(), { notation: "compact", maximumFractionDigits: 1 });
}

function IconBtn({
  label,
  onClick,
  danger,
  title,
  state = "idle",
}: {
  label: string;
  onClick: () => void;
  danger?: boolean;
  title?: string;
  state?: BtnState;
}) {
  const busy = state === "loading";
  const ok = state === "ok";
  return (
    <button
      onClick={onClick}
      disabled={busy}
      title={title || label}
      className={`text-[11px] px-2 py-1 rounded-full transition-all duration-200 inline-flex items-center gap-1.5 ${
        busy ? "ms-btn-busy" : ""
      } ${ok ? "ms-btn-ok" : ""} ${
        danger && !ok
          ? "hover:bg-[var(--ms-error)]/20 hover:text-[var(--ms-error)]"
          : !ok
            ? "hover:bg-[var(--ms-turquoise-glow)] hover:text-[var(--ms-turquoise)]"
            : ""
      }`}
      style={ok ? undefined : { background: "var(--ms-fill-muted)" }}
    >
      {busy ? <span className="ms-spin" aria-hidden /> : null}
      {label}
    </button>
  );
}

function groupByDate(entries: HistoryEntry[]) {
  const map: Record<string, HistoryEntry[]> = {};
  for (const e of entries) {
    const d = new Date(e.created_at.includes("T") ? e.created_at : e.created_at + "Z");
    const key = isNaN(d.getTime())
      ? e.created_at.slice(0, 10)
      : d.toLocaleDateString(locale(), {
          month: "short",
          day: "numeric",
          year: "numeric",
        });
    (map[key] ||= []).push(e);
  }
  return map;
}

function formatTime(iso: string) {
  const d = new Date(iso.includes("T") ? iso : iso + "Z");
  if (isNaN(d.getTime())) return iso;
  return d.toLocaleTimeString(locale(), { hour: "numeric", minute: "2-digit" });
}
