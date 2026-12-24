import * as admin from "firebase-admin";

const WINDOW_MS = 15 * 60 * 1000; // 15 minutes
const MAX_ATTEMPTS_PER_WINDOW = 8;

/**
 * Distributed join-attempt limiter under /party_rate_limits/{partyId}/{uid}.
 * Admin SDK only. Returns true if the attempt is allowed and recorded.
 */
export async function consumeJoinAttempt(
  db: admin.database.Database,
  partyId: string,
  uid: string
): Promise<{ allowed: boolean; retryAfterMs?: number }> {
  const ref = db.ref(`party_rate_limits/${partyId}/${uid}`);
  const now = Date.now();

  const result = await ref.transaction((current) => {
    const cur = current && typeof current === "object" ? current : {};
    const windowStart = typeof cur.windowStart === "number" ? cur.windowStart : now;
    const count = typeof cur.count === "number" ? cur.count : 0;

    if (now - windowStart > WINDOW_MS) {
      return { windowStart: now, count: 1, updatedAt: now };
    }
    if (count >= MAX_ATTEMPTS_PER_WINDOW) {
      return; // abort
    }
    return { windowStart, count: count + 1, updatedAt: now };
  });

  if (!result.committed) {
    const snap = await ref.get();
    const windowStart = snap.child("windowStart").val() as number | null;
    const retryAfterMs =
      windowStart != null ? Math.max(0, WINDOW_MS - (now - windowStart)) : WINDOW_MS;
    return { allowed: false, retryAfterMs };
  }
  return { allowed: true };
}

export async function clearJoinAttempts(
  db: admin.database.Database,
  partyId: string,
  uid: string
): Promise<void> {
  await db.ref(`party_rate_limits/${partyId}/${uid}`).remove();
}
