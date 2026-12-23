import { useState, useEffect } from "react";
import { signIn, signUp, lockDictation, type AuthUser } from "../lib/auth";
import { t } from "../lib/i18n";

export default function AuthPanel({
  onAuthed,
}: {
  onAuthed: (user: AuthUser) => void;
}) {
  const [mode, setMode] = useState<"login" | "signup">("login");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [username, setUsername] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [info, setInfo] = useState("");

  // Login screen visible → hotkey must not dictate.
  useEffect(() => {
    void lockDictation();
  }, []);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    setInfo("");
    try {
      if (mode === "signup") {
        const { user, needsEmailConfirm } = await signUp(email, password, username);
        if (needsEmailConfirm) {
          setInfo(t("auth_confirm_sent"));
          setMode("login");
        } else {
          onAuthed(user);
        }
      } else {
        const user = await signIn(email, password);
        onAuthed(user);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="w-full max-w-md space-y-5">
      <div className="text-center space-y-2">
        <div className="ms-logo ms-logo--lg mx-auto">
          <img
            src="/logo.png"
            srcSet="/logo.png 1x, /logo@2x.png 2x"
            alt="MaxSpeech"
            width={72}
            height={72}
            draggable={false}
          />
        </div>
        <h1 className="text-3xl font-bold accent-gradient-text">
          {t(mode === "login" ? "auth_sign_in" : "auth_create")}
        </h1>
        <p className="text-sm text-[var(--ms-text-dim)]">
          {t("auth_sign_in_body")}
        </p>
      </div>

      <form onSubmit={submit} className="space-y-3">
        {mode === "signup" && (
          <label className="block space-y-1.5">
            <span className="text-xs text-[var(--ms-text-dim)]">{t("auth_username")}</span>
            <input
              type="text"
              autoComplete="username"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              dir="auto"
              className="w-full px-3 py-2.5 rounded-xl bg-[var(--ms-surface)] border border-[var(--ms-border)] text-sm outline-none focus:border-[var(--ms-turquoise)]"
              required
              minLength={2}
            />
          </label>
        )}
        <label className="block space-y-1.5">
          <span className="text-xs text-[var(--ms-text-dim)]">{t("auth_email")}</span>
          <input
            type="email"
            autoComplete="email"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            placeholder="you@email.com"
            className="w-full px-3 py-2.5 rounded-xl bg-[var(--ms-surface)] border border-[var(--ms-border)] text-sm outline-none focus:border-[var(--ms-turquoise)]"
            required
          />
        </label>
        <label className="block space-y-1.5">
          <span className="text-xs text-[var(--ms-text-dim)]">{t("auth_password")}</span>
          <input
            type="password"
            autoComplete={mode === "login" ? "current-password" : "new-password"}
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            placeholder="••••••••"
            className="w-full px-3 py-2.5 rounded-xl bg-[var(--ms-surface)] border border-[var(--ms-border)] text-sm outline-none focus:border-[var(--ms-turquoise)]"
            required
            minLength={6}
          />
        </label>

        {error && <p className="text-sm text-[var(--ms-error)]">{error}</p>}
        {info && <p className="text-sm text-[var(--ms-turquoise)]">{info}</p>}

        <button
          type="submit"
          disabled={busy}
          className="btn-primary w-full px-4 py-2.5 text-sm disabled:opacity-50"
        >
          {busy ? t("loading") : t(mode === "login" ? "auth_sign_in" : "auth_create")}
        </button>
      </form>

      <p className="text-center text-sm text-[var(--ms-text-dim)]">
        <button
          type="button"
          className="text-[var(--ms-turquoise)] hover:underline"
          onClick={() => {
            setMode(mode === "login" ? "signup" : "login");
            setError("");
            setInfo("");
          }}
        >
          {t(mode === "login" ? "auth_no_account" : "auth_have_one")}
        </button>
      </p>
    </div>
  );
}
