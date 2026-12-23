import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import ConfirmModal from "../../components/ConfirmModal";
import { pushCloudSettings } from "../../lib/cloudSync";
import { t } from "../../lib/i18n";

const VARS = ["{clipboard}", "{date}", "{time}"];

interface Macro {
  id: number;
  trigger: string;
  expansion: string;
}

export default function SnippetsPage() {
  const [macros, setMacros] = useState<Macro[]>([]);
  const [trigger, setTrigger] = useState("");
  const [expansion, setExpansion] = useState("");
  const [removing, setRemoving] = useState<Macro | null>(null);
  const expansionRef = useRef<HTMLTextAreaElement>(null);

  async function load() {
    try {
      setMacros(await invoke<Macro[]>("get_macros"));
    } catch {
      setMacros([]);
    }
  }

  useEffect(() => {
    load();
  }, []);

  async function add() {
    if (!trigger.trim() || !expansion.trim()) return;
    await invoke("add_macro", {
      trigger: trigger.trim(),
      expansion: expansion.trim(),
    });
    setTrigger("");
    setExpansion("");
    await load();
    void pushCloudSettings();
  }

  async function remove(id: number) {
    await invoke("delete_macro", { id });
    await load();
    void pushCloudSettings();
  }

  function insertVar(v: string) {
    const el = expansionRef.current;
    if (!el) return setExpansion((e) => e + v);
    const { selectionStart: a, selectionEnd: b } = el;
    setExpansion((e) => e.slice(0, a) + v + e.slice(b));
    requestAnimationFrame(() => {
      el.focus();
      el.setSelectionRange(a + v.length, a + v.length);
    });
  }

  const ready = trigger.trim() !== "" && expansion.trim() !== "";

  return (
    <div className="page-shell space-y-5">
      <header>
        <h1 className="page-title">{t("style_snippets")}</h1>
        <p className="page-subtitle">
          {t("snip_sub")}
        </p>
      </header>

      <form
        className="snip-composer"
        onSubmit={(e) => {
          e.preventDefault();
          void add();
        }}
      >
        <label className="snip-field">
          <span className="snip-label">{t("snip_say")}</span>
          <input
            value={trigger}
            onChange={(e) => setTrigger(e.target.value)}
            placeholder={t("snip_say_hint")}
            className="snip-input"
          />
        </label>
        <label className="snip-field">
          <span className="snip-label">{t("snip_type")}</span>
          <textarea
            dir={expansion ? "auto" : undefined}
            ref={expansionRef}
            value={expansion}
            onChange={(e) => setExpansion(e.target.value)}
            placeholder={t("snip_type_hint")}
            rows={3}
            className="snip-input resize-none"
          />
        </label>
        <div className="snip-foot">
          <div className="snip-vars" role="group" aria-label={t("snip_var")}>
            {VARS.map((v) => (
              <button key={v} type="button" className="snip-var" onClick={() => insertVar(v)}>
                {v}
              </button>
            ))}
          </div>
          <button type="submit" disabled={!ready} className="btn-primary snip-add">
            {t("style_add_snippet")}
          </button>
        </div>
      </form>

      <section className="space-y-2">
        <div className="snip-count">
          {t("style_snippets")} ({macros.length})
        </div>
        {macros.length === 0 && (
          <div className="snip-empty">
            {t("snip_empty")}
          </div>
        )}
        {macros.map((m) => (
          <div key={m.id} className="snip-row">
            <div className="min-w-0 flex-1">
              <div className="snip-trigger">“{m.trigger}”</div>
              <p className="snip-expansion" dir="auto">{m.expansion}</p>
            </div>
            <button
              type="button"
              onClick={() => setRemoving(m)}
              className="snip-remove"
              aria-label={`${t("remove")}: ${m.trigger}`}
              title={t("remove")}
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <path d="M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14" />
              </svg>
            </button>
          </div>
        ))}
      </section>
      <ConfirmModal
        open={removing !== null}
        title={t("remove_title", removing?.trigger ?? "")}
        description={t("cant_undo")}
        confirmLabel={t("remove")}
        destructive
        onCancel={() => setRemoving(null)}
        onConfirm={() => {
          if (removing) void remove(removing.id);
          setRemoving(null);
        }}
      />
    </div>
  );
}
