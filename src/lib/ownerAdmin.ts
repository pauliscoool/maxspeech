import { api } from "./account";
import type { PlanTier } from "./plan";
import { isOwnerAccount } from "./planAccess";

export type CloudPerson = {
  id: string;
  email: string;
  username: string;
  plan_tier: PlanTier;
  usage_bonus: number;
  words_used: number;
  updated_at: string;
};

// The server checks the owner too (verified email in OWNER_EMAILS); this only skips pointless calls.

export async function listCloudPeople(
  ownerEmail: string | null | undefined,
): Promise<CloudPerson[]> {
  if (!isOwnerAccount(ownerEmail)) return [];
  return api<CloudPerson[]>("/api/admin/people");
}

export async function getCloudPerson(
  ownerEmail: string | null | undefined,
  userId: string,
): Promise<CloudPerson> {
  if (!isOwnerAccount(ownerEmail)) throw new Error("Owner only");
  const id = userId.trim();
  if (!id) throw new Error("Enter a user ID");
  return api<CloudPerson>(`/api/admin/people/${encodeURIComponent(id)}`);
}

async function patchPerson(userId: string, body: Record<string, unknown>): Promise<void> {
  await api(`/api/admin/people/${encodeURIComponent(userId)}`, {
    method: "PATCH",
    body: JSON.stringify(body),
  });
}

export async function setCloudPersonPlan(
  ownerEmail: string | null | undefined,
  userId: string,
  tier: PlanTier,
): Promise<void> {
  if (!isOwnerAccount(ownerEmail)) throw new Error("Owner only");
  await patchPerson(userId, { plan_tier: tier });
}

export async function setCloudPersonBonus(
  ownerEmail: string | null | undefined,
  userId: string,
  bonus: number,
  weekStart: string,
): Promise<void> {
  if (!isOwnerAccount(ownerEmail)) throw new Error("Owner only");
  await patchPerson(userId, { usage_bonus: Math.max(0, Math.floor(bonus)), week_start: weekStart });
}

export async function setCloudPersonWordsUsed(
  ownerEmail: string | null | undefined,
  userId: string,
  words: number,
  weekStart: string,
): Promise<void> {
  if (!isOwnerAccount(ownerEmail)) throw new Error("Owner only");
  await patchPerson(userId, { words_used: Math.max(0, Math.floor(words)), week_start: weekStart });
}
