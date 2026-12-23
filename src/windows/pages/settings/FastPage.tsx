import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import ConfirmModal from "../../../components/ConfirmModal";
import { t } from "../../../lib/i18n";
import type { PlanStatus } from "../../../lib/plan";
import { Section, SettingsToggle } from "./parts";

type LocalModelStatus = {
  total_bytes: number;
  installed_bytes: number;
  installed: boolean;
  downloading: boolean;
};

const mb = (bytes: number) => `${Math.round(bytes / 1_000_000)} MB`;

/** Optional on-device speech. Size is shown before download; cloud stays the fallback. */
export default function FastPage() {
  const [status, setStatus] = useState<LocalModelStatus | null>(null);
  const [useLocal, setUseLocal] = useState(false);
  const [done, setDone] = useState(0);
  const [error, setError] = useState("");
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [confirmDownload, setConfirmDownload] = useState(false);
  const [paid, setPaid] = useState(false);

  const refresh = async () => {
    const plan = await invoke<PlanStatus>("get_plan_status");
    setPaid(plan.tier !== "free" || plan.daily_seconds_limit == null);
    const st = await invoke<LocalModelStatus>("local_model_status");
    setStatus(st);
    setDone(st.installed_bytes);
    setUseLocal(st.installed && (await invoke<string>("get_setting", { key: "use_local_model" })) === "true");
  };

  useEffect(() => {
    void refresh();
    const un = listen<{ done: number; total: number }>("local-model-progress", (e) => setDone(e.payload.done));
    return () => {
      void un.then((f) => f());
    };
  }, []);

  if (!status) return null;
  const total = mb(status.total_bytes);
  const left = mb(status.total_bytes - status.installed_bytes);
  const pct = status.total_bytes ? Math.min(100, Math.round((done / status.total_bytes) * 100)) : 0;

  const run = async (command: string) => {
    setError("");
    try {
      await invoke(command);
    } catch (e) {
      setError(String(e));
    }
    await refresh();
  };

  const toggle = async () => {
    const next = !useLocal;
    try {
      await invoke("set_setting", { key: "use_local_model", value: String(next) });
      setUseLocal(next);
    } catch (e) {
      setError(String(e));
    }
  };

  return (
    <>
      <Section>
        <SettingsToggle
          title={t("fast_use")}
          desc={t(!paid ? "fast_locked_pc" : status.installed ? "fast_ready_pc" : "fast_missing")}
          checked={useLocal}
          onChange={() => void toggle()}
          disabled={!paid || !status.installed}
        />
        <div className="settings-row settings-row-stack">
          <div className="settings-row-text">
            <div className="settings-row-title">{t("fast_files", total)}</div>
            <div className="settings-row-desc">{t("fast_body")}</div>
          </div>
          {status.downloading ? (
            <div className="flex items-center gap-3">
              <div className="flex-1 h-2 rounded-full overflow-hidden bg-[var(--ms-fill-muted)]">
                <div className="h-full bg-[var(--ms-turquoise)]" style={{ width: `${pct}%` }} />
              </div>
              <span className="text-xs tabular-nums shrink-0" dir="ltr">
                {mb(done)} / {total}
              </span>
              <button type="button" className="btn-primary px-4 py-2 text-xs" onClick={() => void invoke("local_model_cancel")}>
                {t("cancel")}
              </button>
            </div>
          ) : status.installed ? (
            <button type="button" className="btn-danger-soft px-4 py-2 text-xs self-start" onClick={() => setConfirmDelete(true)}>
              {t("fast_delete", total)}
            </button>
          ) : !paid ? null : (
            <button
              type="button"
              className="btn-primary px-4 py-2 text-xs self-start"
              onClick={() => setConfirmDownload(true)}
            >
              {status.installed_bytes > 0
                ? t("fast_resume", left)
                : t("fast_download", total)}
            </button>
          )}
          {error ? <div className="text-xs text-[var(--ms-orange)]">{error}</div> : null}
        </div>
      </Section>
      <ConfirmModal
        open={confirmDelete}
        title={t("fast_delete_title")}
        description={t("fast_delete_body", total)}
        confirmLabel={t("delete")}
        destructive
        onCancel={() => setConfirmDelete(false)}
        onConfirm={() => {
          setConfirmDelete(false);
          void run("local_model_delete");
        }}
      />
      <ConfirmModal
        open={confirmDownload}
        title={t("fast_download_title")}
        description={t("fast_download_body", left)}
        confirmLabel={t("fast_download", left)}
        onCancel={() => setConfirmDownload(false)}
        onConfirm={() => {
          setConfirmDownload(false);
          setStatus({ ...status, downloading: true });
          void run("local_model_download");
        }}
      />
    </>
  );
}
