import { invoke } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";

/** Shared MaxSpeech / Maximus Dev accounts on the VPS (replaced Supabase Auth). */
export const ACCOUNTS_URL =
  (import.meta.env.VITE_ACCOUNTS_URL as string | undefined) || "https://maxspeech.maximus-dev.com";

export type AccountUser = { id: string; email: string; email_verified: boolean; username: string };
export type Session = { access_token: string; refresh_token: string; expires_at: number; user: AccountUser };
type TokenResponse = { access_token: string; refresh_token: string; expires_in: number; user: AccountUser };
export type OAuthProvider = "google" | "github";

const SESSION_KEY = "maxspeech_account_session";
const listeners = new Set<(s: Session | null) => void>();
let refreshing: Promise<Session | null> | null = null;

export function currentSession(): Session | null {
  try {
    const raw = localStorage.getItem(SESSION_KEY);
    const s = raw ? (JSON.parse(raw) as Session) : null;
    return s?.refresh_token && s.user?.id ? s : null;
  } catch {
    return null;
  }
}

function store(s: Session | null): void {
  try {
    if (s) localStorage.setItem(SESSION_KEY, JSON.stringify(s));
    else localStorage.removeItem(SESSION_KEY);
  } catch {
    /* ignore */
  }
  for (const cb of listeners) cb(s);
}

function toSession(t: TokenResponse): Session {
  return {
    access_token: t.access_token,
    refresh_token: t.refresh_token,
    expires_at: Date.now() + t.expires_in * 1000,
    user: t.user,
  };
}

export function onSessionChange(cb: (s: Session | null) => void): () => void {
  listeners.add(cb);
  return () => listeners.delete(cb);
}

async function call<T>(path: string, init: RequestInit = {}, token?: string): Promise<T> {
  const headers: Record<string, string> = { "Content-Type": "application/json" };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${ACCOUNTS_URL}${path}`, { ...init, headers: { ...headers, ...(init.headers as object) } });
  if (res.status === 204) return undefined as T;
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const detail = typeof data?.detail === "string" ? data.detail : `Request failed (${res.status})`;
    throw Object.assign(new Error(detail), { status: res.status });
  }
  return data as T;
}

const post = <T>(path: string, body: unknown, token?: string) =>
  call<T>(path, { method: "POST", body: JSON.stringify(body) }, token);

/** Valid access token, refreshed when under a minute is left. One refresh at a time (the server treats a reused refresh token as theft). */
export async function accessToken(): Promise<string | null> {
  const s = currentSession();
  if (!s) return null;
  if (s.expires_at - Date.now() > 60_000) return s.access_token;
  refreshing ??= post<TokenResponse>("/auth/token", { grant_type: "refresh_token", refresh_token: s.refresh_token })
    .then((t) => {
      const next = toSession(t);
      store(next);
      return next;
    })
    .catch((e: { status?: number }) => {
      // Only a definite "no" ends the session; offline keeps it for later.
      if (e.status === 401) store(null);
      return null;
    })
    .finally(() => {
      refreshing = null;
    });
  return (await refreshing)?.access_token ?? null;
}

/** Authenticated JSON call to the accounts server; throws when signed out. */
export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = await accessToken();
  if (!token) throw Object.assign(new Error("Sign in again."), { status: 401 });
  return call<T>(path, init, token);
}

export async function passwordSignIn(email: string, password: string): Promise<Session> {
  const s = toSession(await post<TokenResponse>("/auth/login", { email, password }));
  store(s);
  return s;
}

export async function signUpRequest(email: string, password: string, username: string): Promise<string> {
  return (await post<{ message: string }>("/auth/signup", { email, password, username })).message;
}

export async function requestPasswordReset(email: string): Promise<string> {
  return (await post<{ message: string }>("/auth/password/forgot", { email })).message;
}

function b64url(bytes: Uint8Array): string {
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function randomString(): string {
  return b64url(crypto.getRandomValues(new Uint8Array(32)));
}

/** Google / GitHub in the system browser; the code comes back to a loopback port and is redeemed with PKCE. */
export async function oauthSignIn(provider: OAuthProvider): Promise<Session> {
  const verifier = randomString();
  const state = randomString();
  const challenge = b64url(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier))));
  const port = await invoke<number>("oauth_loopback_listen");
  const redirectUri = `http://127.0.0.1:${port}/callback`;
  const params = new URLSearchParams({ redirect_uri: redirectUri, code_challenge: challenge, state });
  const waiting = invoke<string>("oauth_loopback_wait");
  await openUrl(`${ACCOUNTS_URL}/auth/oauth/${provider}/start?${params}`);
  const back = new URLSearchParams(await waiting);
  if (back.get("state") !== state) throw new Error("Sign-in did not match this window. Try again.");
  const error = back.get("error");
  if (error === "email_not_verified") throw new Error("Verify the email on that account first, then try again.");
  if (error) throw new Error("Sign-in was cancelled.");
  const s = toSession(
    await post<TokenResponse>("/auth/token", {
      grant_type: "authorization_code",
      code: back.get("code") ?? "",
      code_verifier: verifier,
      redirect_uri: redirectUri,
    }),
  );
  store(s);
  return s;
}

export async function signOutAccount(): Promise<void> {
  const s = currentSession();
  store(null);
  if (s) await post("/auth/logout", { refresh_token: s.refresh_token }).catch(() => undefined);
}

export type AccountProfile = {
  id: string;
  email: string;
  username: string;
  plan_tier: "free" | "starter" | "pro" | "max";
  plan_updated_at: string | null;
  is_owner: boolean;
};

export const getProfile = () => api<AccountProfile>("/api/me/profile");
