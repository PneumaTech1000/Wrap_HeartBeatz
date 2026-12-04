import type { Env } from "./env";
import { HttpError } from "./auth";

async function rtdbGet(
  env: Env,
  path: string,
  idToken: string
): Promise<unknown> {
  const host = env.FIREBASE_DATABASE_HOST.replace(/\/$/, "");
  const url =
    `https://${host}/${path.replace(/^\//, "")}.json` +
    `?auth=${encodeURIComponent(idToken)}`;
  const res = await fetch(url, {
    method: "GET",
    headers: { Accept: "application/json" },
  });
  if (res.status === 401 || res.status === 403) {
    throw new HttpError(403, "rtdb_permission_denied");
  }
  if (!res.ok) {
    throw new HttpError(502, "rtdb_unavailable", `status=${res.status}`);
  }
  const text = await res.text();
  if (!text || text === "null") return null;
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

export async function assertPartyOwner(
  env: Env,
  partyId: string,
  uid: string,
  idToken: string
): Promise<void> {
  const owner = await rtdbGet(env, `parties/${partyId}/ownerId`, idToken);
  if (owner !== uid) {
    throw new HttpError(403, "not_party_owner");
  }
}

export async function assertPartyMember(
  env: Env,
  partyId: string,
  uid: string,
  idToken: string
): Promise<void> {
  const owner = await rtdbGet(env, `parties/${partyId}/ownerId`, idToken);
  if (owner === uid) return;

  const member = await rtdbGet(env, `parties/${partyId}/members/${uid}`, idToken);
  if (member != null) return;

  const authed = await rtdbGet(
    env,
    `parties/${partyId}/authenticatedUsers/${uid}`,
    idToken
  );
  if (authed != null) return;

  throw new HttpError(403, "not_party_member");
}
