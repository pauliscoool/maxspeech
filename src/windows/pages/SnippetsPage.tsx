import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { pushCloudSettings } from "../../lib/cloudSync";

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
        <h1 className="page-title">Snippets</h1>
        <p className="page-subtitle">
          Say a short phrase and MaxSpeech types the full text for you.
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
          <span className="snip-label">When I say</span>
          <input
            value={trigger}
            onChange={(e) => setTrigger(e.target.value)}
            placeholder="sign off"
            className="snip-input"
          />
        </label>
        <label className="snip-field">
          <span className="snip-label">Type this</span>
          <textarea
            ref={expansionRef}
            value={expansion}
            onChange={(e) => setExpansion(e.target.value)}
            placeholder={"Thanks,\nPaul"}
            rows={3}
            className="snip-input resize-none"
          />
        </label>
        <div className="snip-foot">
          <div className="snip-vars" aria-label="Insert a variable">
            {VARS.map((v) => (
              <button key={v} type="button" className="snip-var" onClick={() => insertVar(v)}>
                {v}
              </button>
            ))}
          </div>
          <button type="submit" disabled={!ready} className="btn-primary snip-add">
            Add snippet
          </button>
        </div>
      </form>

      <section className="space-y-2">
        <div className="snip-count">
          {macros.length} {macros.length === 1 ? "snippet" : "snippets"}
        </div>
        {macros.length === 0 && (
          <div className="snip-empty">
            Nothing here yet. Try “sign off” → your email signature.
          </div>
        )}
        {macros.map((m) => (
          <div key={m.id} className="snip-row">
            <div className="min-w-0 flex-1">
              <div className="snip-trigger">“{m.trigger}”</div>
              <p className="snip-expansion">{m.expansion}</p>
            </div>
            <button
              type="button"
              onClick={() => remove(m.id)}
              className="snip-remove"
              aria-label={`Remove snippet ${m.trigger}`}
              title="Remove"
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <path d="M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14" />
              </svg>
            </button>
          </div>
        ))}
      </section>
    </div>
  );
}
