import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import ConfirmModal from "../../components/ConfirmModal";
import { pushCloudSettings } from "../../lib/cloudSync";
import { t } from "../../lib/i18n";

interface DictWord {
  id: number;
  word: string;
  boost: number;
}

export default function DictionaryPage() {
  const [words, setWords] = useState<DictWord[]>([]);
  const [input, setInput] = useState("");
  const [removing, setRemoving] = useState<DictWord | null>(null);

  async function load() {
    try {
      setWords(await invoke<DictWord[]>("get_dictionary"));
    } catch {
      setWords([]);
    }
  }

  useEffect(() => {
    load();
  }, []);

  async function add() {
    const w = input.trim();
    if (!w) return;
    await invoke("add_dict_word", { word: w });
    setInput("");
    await load();
    void pushCloudSettings();
  }

  async function remove(id: number) {
    await invoke("delete_dict_word", { id });
    await load();
    void pushCloudSettings();
  }

  return (
    <div className="page-shell space-y-5">
      <header>
        <h1 className="page-title">{t("style_dictionary")}</h1>
        <p className="page-subtitle">
          {t("dict_sub")}
        </p>
      </header>

      <div className="flex gap-2">
        <input
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={(e) => e.key === "Enter" && add()}
          placeholder={t("style_word_hint")}
          className="input-field flex-1 min-w-0 px-3 py-2.5 text-sm"
        />
        <button
          onClick={add}
          disabled={!input.trim()}
          className="btn-primary px-4 py-2.5 text-sm shrink-0"
        >
          {t("add")}
        </button>
      </div>

      <div className="space-y-2">
        {words.length === 0 && (
          <div className="surface-card p-8 text-center text-sm text-[var(--ms-text-dim)]">
            {t("dict_empty")}
          </div>
        )}
        {words.map((w) => (
          <div
            key={w.id}
            className="surface-card px-4 py-3 flex items-center justify-between gap-3"
          >
            <span className="text-sm truncate">{w.word}</span>
            <button
              onClick={() => setRemoving(w)}
              className="text-xs text-[var(--ms-text-dim)] hover:text-[var(--ms-error)] transition-colors shrink-0"
            >
              {t("remove")}
            </button>
          </div>
        ))}
      </div>
      <ConfirmModal
        open={removing !== null}
        title={t("remove_title", removing?.word ?? "")}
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
