import {
  api,
  currentSession,
  getProfile,
  oauthSignIn,
  onSessionChange,
  passwordSignIn,
  signOutAccount,
  signUpRequest,
  type OAuthProvider,
} from "./account";
import type { PlanTier } from "./plan";
import { pullCloudSettings } from "./cloudSync";

export type AuthUser = {
  id: string;
  email: string;
  username: string;
  planTier: PlanTier;
  /** True when using offline/local mode (no account session). */
  local?: boolean;
};

const LOCAL_SESSION_KEY = "maxspeech_local_session";
/** Never block the shell on a slow/offline account server. */
const CLOUD_SESSION_TIMEOUT_MS = 8_000;

const LOCAL_USER: AuthUser = {
  id: "local-user",
  email: "local@maxspeech.app",
  username: "Local",
  planTier: "free",
  local: true,
};

function usernameFromEmail(email: string): string {
  const part = email.split("@")[0]?.trim();
  return part && part.length > 0 ? part : "user";
}

function readLocalUser(): AuthUser | null {
  try {
    const raw = localStorage.getItem(LOCAL_SESSION_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as AuthUser;
    if (!parsed?.id || !parsed.local) return null;
    return { ...LOCAL_USER, ...parsed, planTier: "free", local: true };
  } catch {
    return null;
  }
}

function writeLocalUser(user: AuthUser): void {
  try {
    localStorage.setItem(LOCAL_SESSION_KEY, JSON.stringify(user));
  } catch {
    /* ignore */
  }
}

function clearLocalUser(): void {
  try {
    localStorage.removeItem(LOCAL_SESSION_KEY);
  } catch {
    /* ignore */
  }
}

async function restoreFromDeviceStore(): Promise<AuthUser | null> {
  try {
    const { invoke } = await import("@tauri-apps/api/core");
    const unlocked = await invoke<string | null>("get_setting", {
      key: "dictation_unlocked",
    });
    const email = await invoke<string | null>("get_setting", { key: "account_email" });
    if (unlocked !== "true") return null;
    const cleanEmail = (email ?? "").trim().toLowerCase();
    if (!cleanEmail) return null;

    if (cleanEmail === LOCAL_USER.email) {
      writeLocalUser(LOCAL_USER);
      return LOCAL_USER;
    }

    const plan = await invoke<{ tier: PlanTier }>("get_plan_status");
    return {
      id: "device-session",
      email: cleanEmail,
      username: usernameFromEmail(cleanEmail),
      planTier: plan.tier ?? "free",
    };
  } catch {
    return null;
  }
}

/** Skip cloud auth — use this device only (settings/history stay local). */
export async function signInLocal(): Promise<AuthUser> {
  clearLocalUser();
  writeLocalUser(LOCAL_USER);
  await unlockDictation(LOCAL_USER.email);
  return LOCAL_USER;
}

export async function getSessionUser(): Promise<AuthUser | null> {
  // Local / SQLite session first — never block the window on a network refresh.
  const local = readLocalUser();
  if (local) {
    void unlockDictation(local.email);
    return local;
  }
  const restored = await restoreFromDeviceStore();
  if (restored) {
    void unlockDictation(restored.email);
    return restored;
  }

  const cloud = await cloudUser();
  if (cloud) {
    clearLocalUser();
    await unlockDictation(cloud.email);
    return cloud;
  }

  return null;
}

/** The signed-in account with its server plan. Offline keeps the account with the plan this PC last had. */
async function cloudUser(): Promise<AuthUser | null> {
  const s = currentSession();
  if (!s) return null;
  try {
    const p = await Promise.race([
      getProfile(),
      new Promise<never>((_, reject) =>
        window.setTimeout(() => reject(new Error("timeout")), CLOUD_SESSION_TIMEOUT_MS),
      ),
    ]);
    return { id: p.id, email: p.email, username: p.username, planTier: p.plan_tier };
  } catch (e) {
    if ((e as { status?: number }).status === 401) return null;
    let planTier: PlanTier = "free";
    try {
      const { invoke } = await import("@tauri-apps/api/core");
      planTier = (await invoke<{ tier: PlanTier }>("get_plan_status")).tier ?? "free";
    } catch {
      /* ignore */
    }
    return { id: s.user.id, email: s.user.email, username: s.user.username, planTier };
  }
}

async function finishCloudSignIn(): Promise<AuthUser> {
  clearLocalUser();
  const user = await cloudUser();
  if (!user) throw new Error("Sign in failed.");
  await unlockDictation(user.email);
  await pullCloudSettings();
  return user;
}

export async function signUp(
  email: string,
  password: string,
  username: string,
): Promise<{ user: AuthUser; needsEmailConfirm: boolean }> {
  const cleanEmail = email.trim().toLowerCase();
  const cleanUser = username.trim().slice(0, 64) || usernameFromEmail(cleanEmail);
  await signUpRequest(cleanEmail, password, cleanUser);
  // The server answers the same for new and existing emails; the account works once the email link is opened.
  return {
    user: { id: "", email: cleanEmail, username: cleanUser, planTier: "free" },
    needsEmailConfirm: true,
  };
}

export async function signIn(
  email: string,
  password: string,
): Promise<AuthUser> {
  await passwordSignIn(email.trim().toLowerCase(), password);
  return finishCloudSignIn();
}

/** Google or GitHub in the browser; same account as email sign-in when the email matches. */
export async function signInWithProvider(provider: OAuthProvider): Promise<AuthUser> {
  await oauthSignIn(provider);
  return finishCloudSignIn();
}

export async function signOut(): Promise<void> {
  clearLocalUser();
  await lockDictation();
  await signOutAccount();
}

async function persistAccountEmail(email: string): Promise<void> {
  try {
    const { invoke } = await import("@tauri-apps/api/core");
    await invoke("set_setting", {
      key: "account_email",
      value: email.trim().toLowerCase(),
    });
  } catch {
    /* ignore when not in Tauri */
  }
}

/** Unlock (or lock) the Rust hotkey gate. Login screen must call lockDictation(). */
export async function unlockDictation(email: string): Promise<void> {
  try {
    const { invoke } = await import("@tauri-apps/api/core");
    await persistAccountEmail(email);
    await invoke("set_setting", { key: "dictation_unlocked", value: "true" });
  } catch {
    /* ignore */
  }
}

export async function lockDictation(): Promise<void> {
  try {
    const { invoke } = await import("@tauri-apps/api/core");
    await invoke("set_setting", { key: "dictation_unlocked", value: "false" });
    await invoke("set_setting", { key: "account_email", value: "" });
  } catch {
    /* ignore */
  }
}

/** Only the owner can change a plan without paying (Stripe sets everyone else's on the server). */
export async function updateCloudPlan(tier: PlanTier): Promise<void> {
  const uid = currentSession()?.user.id;
  if (!uid) return;
  await api(`/api/admin/people/${uid}`, {
    method: "PATCH",
    body: JSON.stringify({ plan_tier: tier }),
  }).catch((e: { status?: number }) => {
    if (e.status !== 403) throw e;
  });
}

export function onAuthChange(cb: (user: AuthUser | null) => void): () => void {
  return onSessionChange((session) => {
    void (async () => {
      if (!session) {
        const local = readLocalUser();
        if (local) {
          await unlockDictation(local.email);
          cb(local);
          return;
        }
        const restored = await restoreFromDeviceStore();
        if (restored) {
          await unlockDictation(restored.email);
          cb(restored);
          return;
        }
        await lockDictation();
        cb(null);
        return;
      }
      clearLocalUser();
      const user = await cloudUser();
      if (user) {
        await unlockDictation(user.email);
        cb(user);
      } else {
        await lockDictation();
        cb(null);
      }
    })();
  });
}
