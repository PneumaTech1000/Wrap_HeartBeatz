import * as admin from "firebase-admin";
import { HttpsError } from "firebase-functions/v2/https";
import { hashPin, isValidPinFormat, normalizePin, PIN_ALGO, verifyPin } from "./pin";
import { clearJoinAttempts, consumeJoinAttempt } from "./rateLimit";

export const SCHEMA_VERSION = 1;

export type Lifecycle = "creating" | "active" | "closing" | "closed";

function db(): admin.database.Database {
  return admin.database();
}

function requireUid(auth: { uid: string } | undefined): string {
  if (!auth?.uid) {
    throw new HttpsError("unauthenticated", "Sign in required.");
  }
  return auth.uid;
}

function validatePartyName(name: unknown): string {
  if (typeof name !== "string") {
    throw new HttpsError("invalid-argument", "partyName must be a string.");
  }
  const trimmed = name.trim();
  if (trimmed.length < 1 || trimmed.length > 100) {
    throw new HttpsError("invalid-argument", "partyName must be 1–100 characters.");
  }
  return trimmed;
}

async function loadDisplayName(uid: string): Promise<string> {
  const snap = await db().ref(`users/${uid}/displayName`).get();
  const name = snap.val();
  if (typeof name === "string" && name.trim().length > 0) {
    return name.trim().slice(0, 80);
  }
  return "Player";
}

async function readParty(partyId: string): Promise<Record<string, unknown> | null> {
  const snap = await db().ref(`parties/${partyId}`).get();
  if (!snap.exists()) return null;
  return snap.val() as Record<string, unknown>;
}

/**
 * createParty — Admin writes party + optional secret verifier + discovery + owner membership.
 */
export async function createParty(
  auth: { uid: string } | undefined,
  data: { partyName?: unknown; passwordProtected?: unknown; pin?: unknown }
): Promise<{
  partyId: string;
  partyName: string;
  passwordProtected: boolean;
  lifecycle: Lifecycle;
  schemaVersion: number;
}> {
  const uid = requireUid(auth);
  const partyName = validatePartyName(data.partyName);
  const passwordProtected = Boolean(data.passwordProtected);
  let pin: string | null = null;

  if (passwordProtected) {
    if (typeof data.pin !== "string" || !isValidPinFormat(data.pin)) {
      throw new HttpsError(
        "invalid-argument",
        "PIN must be 4–12 alphanumeric characters when passwordProtected is true."
      );
    }
    pin = normalizePin(data.pin);
  }

  const partyRef = db().ref("parties").push();
  const partyId = partyRef.key;
  if (!partyId) {
    throw new HttpsError("internal", "Failed to allocate partyId.");
  }

  const now = Date.now();
  const displayName = await loadDisplayName(uid);

  // Single non-overlapping multi-path update: complete party tree under one parent
  // path, plus separate discovery/secrets roots (RTDB forbids parent+child overlaps).
  const partyTree: Record<string, unknown> = {
    schemaVersion: SCHEMA_VERSION,
    lifecycle: "active" as Lifecycle,
    partyId,
    partyName,
    ownerId: uid,
    timestamp: now,
    passwordProtected,
    members: {
      [uid]: {
        uid,
        displayName,
        role: "owner",
        joinedAt: now,
      },
    },
    authenticatedUsers: {
      [uid]: true,
    },
    sync: {
      updatedAt: now,
      isPlaying: false,
      positionMs: 0,
      durationMs: 0,
    },
    venue: {
      mode: "cloud_url",
      updatedAt: now,
    },
  };

  const discovery = {
    partyId,
    partyName,
    ownerId: uid,
    timestamp: now,
    passwordProtected,
    memberCount: 1,
  };

  const updates: Record<string, unknown> = {
    [`parties/${partyId}`]: partyTree,
    [`party_discovery/${partyId}`]: discovery,
  };

  if (pin) {
    updates[`party_secrets/${partyId}`] = {
      ownerId: uid,
      pinVerifier: hashPin(pin),
      pinAlgo: PIN_ALGO,
      updatedAt: now,
    };
  }

  await db().ref().update(updates);

  return {
    partyId,
    partyName,
    passwordProtected,
    lifecycle: "active",
    schemaVersion: SCHEMA_VERSION,
  };
}

/**
 * joinParty — rate-limited PIN verify; membership without storing PIN.
 */
export async function joinParty(
  auth: { uid: string } | undefined,
  data: { partyId?: unknown; pin?: unknown }
): Promise<{ partyId: string; role: string; joinedAt: number }> {
  const uid = requireUid(auth);
  if (typeof data.partyId !== "string" || data.partyId.trim().length === 0) {
    throw new HttpsError("invalid-argument", "partyId is required.");
  }
  const partyId = data.partyId.trim();

  const rate = await consumeJoinAttempt(db(), partyId, uid);
  if (!rate.allowed) {
    throw new HttpsError(
      "resource-exhausted",
      "Too many join attempts. Try again later.",
      { retryAfterMs: rate.retryAfterMs ?? 0 }
    );
  }

  const party = await readParty(partyId);
  if (!party) {
    // Generic message — avoid party existence oracle when possible
    throw new HttpsError("not-found", "Party not available.");
  }

  const lifecycle = String(party.lifecycle ?? "active");
  if (lifecycle !== "active") {
    throw new HttpsError("failed-precondition", "Party is not accepting members.");
  }

  const ownerId = String(party.ownerId ?? "");
  if (ownerId === uid) {
    // Owner is already a member
    return { partyId, role: "owner", joinedAt: Date.now() };
  }

  const memberSnap = await db().ref(`parties/${partyId}/members/${uid}`).get();
  if (memberSnap.exists()) {
    await clearJoinAttempts(db(), partyId, uid);
    return {
      partyId,
      role: String(memberSnap.child("role").val() ?? "member"),
      joinedAt: Number(memberSnap.child("joinedAt").val() ?? Date.now()),
    };
  }

  const passwordProtected = Boolean(party.passwordProtected);
  if (passwordProtected) {
    const secretSnap = await db().ref(`party_secrets/${partyId}`).get();
    if (!secretSnap.exists()) {
      throw new HttpsError("failed-precondition", "Party not available.");
    }
    const verifier = secretSnap.child("pinVerifier").val();
    const pin =
      typeof data.pin === "string" ? normalizePin(data.pin) : "";
    if (!pin || typeof verifier !== "string" || !verifyPin(pin, verifier)) {
      throw new HttpsError("permission-denied", "Invalid credentials.");
    }
  }

  const now = Date.now();
  const displayName = await loadDisplayName(uid);
  const memberRecord = {
    uid,
    displayName,
    role: "member",
    joinedAt: now,
  };

  const discoveryCountSnap = await db().ref(`party_discovery/${partyId}/memberCount`).get();
  const prevCount = Number(discoveryCountSnap.val() ?? 1);

  await db().ref().update({
    [`parties/${partyId}/members/${uid}`]: memberRecord,
    [`parties/${partyId}/authenticatedUsers/${uid}`]: true,
    [`party_discovery/${partyId}/memberCount`]: prevCount + 1,
  });

  await clearJoinAttempts(db(), partyId, uid);

  return { partyId, role: "member", joinedAt: now };
}

/**
 * leaveParty — non-owners only; paired removal of members + authenticatedUsers.
 */
export async function leaveParty(
  auth: { uid: string } | undefined,
  data: { partyId?: unknown }
): Promise<{ partyId: string; left: boolean }> {
  const uid = requireUid(auth);
  if (typeof data.partyId !== "string" || !data.partyId.trim()) {
    throw new HttpsError("invalid-argument", "partyId is required.");
  }
  const partyId = data.partyId.trim();
  const party = await readParty(partyId);
  if (!party) {
    return { partyId, left: true };
  }

  if (String(party.ownerId) === uid) {
    throw new HttpsError(
      "failed-precondition",
      "Owner cannot leave; call closeParty instead."
    );
  }

  await db().ref().update({
    [`parties/${partyId}/members/${uid}`]: null,
    [`parties/${partyId}/authenticatedUsers/${uid}`]: null,
  });

  const discoveryRef = db().ref(`party_discovery/${partyId}/memberCount`);
  await discoveryRef.transaction((c) => {
    const n = typeof c === "number" ? c : 1;
    return Math.max(0, n - 1);
  });

  return { partyId, left: true };
}

/**
 * removeMember — owner removes a non-owner member.
 */
export async function removeMember(
  auth: { uid: string } | undefined,
  data: { partyId?: unknown; memberUid?: unknown }
): Promise<{ partyId: string; removed: string }> {
  const uid = requireUid(auth);
  if (typeof data.partyId !== "string" || !data.partyId.trim()) {
    throw new HttpsError("invalid-argument", "partyId is required.");
  }
  if (typeof data.memberUid !== "string" || !data.memberUid.trim()) {
    throw new HttpsError("invalid-argument", "memberUid is required.");
  }
  const partyId = data.partyId.trim();
  const memberUid = data.memberUid.trim();

  const party = await readParty(partyId);
  if (!party) {
    throw new HttpsError("not-found", "Party not available.");
  }
  if (String(party.ownerId) !== uid) {
    throw new HttpsError("permission-denied", "Only the owner can remove members.");
  }
  if (memberUid === uid) {
    throw new HttpsError("invalid-argument", "Cannot remove the owner.");
  }

  await db().ref().update({
    [`parties/${partyId}/members/${memberUid}`]: null,
    [`parties/${partyId}/authenticatedUsers/${memberUid}`]: null,
  });

  await db()
    .ref(`party_discovery/${partyId}/memberCount`)
    .transaction((c) => {
      const n = typeof c === "number" ? c : 1;
      return Math.max(0, n - 1);
    });

  return { partyId, removed: memberUid };
}

/**
 * closeParty — recoverable saga: closing → purge queue → strip secrets/discovery → remove party.
 */
export async function closeParty(
  auth: { uid: string } | undefined,
  data: { partyId?: unknown }
): Promise<{ partyId: string; lifecycle: Lifecycle; cleanupPending: boolean }> {
  const uid = requireUid(auth);
  if (typeof data.partyId !== "string" || !data.partyId.trim()) {
    throw new HttpsError("invalid-argument", "partyId is required.");
  }
  const partyId = data.partyId.trim();
  const party = await readParty(partyId);

  if (!party) {
    // Idempotent for RTDB party node. Do NOT clear cleanup queue — media may still be pending.
    const q = await db().ref(`party_cleanup_queue/${partyId}`).get();
    const pending = q.exists();
    return { partyId, lifecycle: "closed", cleanupPending: pending };
  }

  if (String(party.ownerId) !== uid) {
    throw new HttpsError("permission-denied", "Only the owner can close the party.");
  }

  const lifecycle = String(party.lifecycle ?? "active") as Lifecycle;
  if (lifecycle === "closed") {
    return { partyId, lifecycle: "closed", cleanupPending: false };
  }

  const now = Date.now();

  // Step: mark closing (blocks joins) while ownership metadata still exists
  await db().ref(`parties/${partyId}/lifecycle`).set("closing");

  await db().ref(`party_cleanup_queue/${partyId}`).set({
    partyId,
    ownerId: uid,
    status: "pending",
    createdAt: now,
    updatedAt: now,
    attempts: 0,
  });

  // Server-to-server purge: shared secret (not Firebase custom token).
  // Custom tokens are not ID tokens and Worker JWT verification would reject them.
  let mediaPurged = false;
  const purgeUrl = process.env.PARTY_MEDIA_PURGE_URL;
  const purgeSecret = process.env.PARTY_MEDIA_PURGE_SECRET;
  if (purgeUrl && purgeSecret) {
    try {
      const res = await fetch(purgeUrl, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${purgeSecret}`,
          "X-HeartBeatz-Purge": "1",
          "X-Party-Id": partyId,
        },
        body: JSON.stringify({ partyId, ownerId: uid }),
      });
      if (res.ok) {
        mediaPurged = true;
        await db().ref(`party_cleanup_queue/${partyId}`).update({
          status: "media_purged",
          updatedAt: Date.now(),
        });
      } else {
        const bodyText = await res.text().catch(() => "");
        await db().ref(`party_cleanup_queue/${partyId}`).update({
          status: "media_purge_failed",
          lastError: `HTTP ${res.status} ${bodyText}`.slice(0, 500),
          updatedAt: Date.now(),
          attempts: 1,
        });
      }
    } catch (e) {
      await db().ref(`party_cleanup_queue/${partyId}`).update({
        status: "media_purge_failed",
        lastError: e instanceof Error ? e.message : "purge_error",
        updatedAt: Date.now(),
        attempts: 1,
      });
    }
  } else if (purgeUrl && !purgeSecret) {
    await db().ref(`party_cleanup_queue/${partyId}`).update({
      status: "media_purge_failed",
      lastError: "PARTY_MEDIA_PURGE_SECRET not configured",
      updatedAt: Date.now(),
      attempts: 1,
    });
  } else {
    // No Worker configured — treat media as N/A and continue RTDB strip
    mediaPurged = true;
    await db().ref(`party_cleanup_queue/${partyId}`).update({
      status: "media_purge_skipped_no_worker",
      updatedAt: Date.now(),
    });
  }

  // Always strip client-visible RTDB state. Keep cleanup queue if media still pending
  // so a scheduled retry can purge R2 without requiring the party node.
  const strip: Record<string, null> = {
    [`party_discovery/${partyId}`]: null,
    [`party_secrets/${partyId}`]: null,
    [`party_rate_limits/${partyId}`]: null,
    [`parties/${partyId}`]: null,
  };
  await db().ref().update(strip);

  if (mediaPurged) {
    await db().ref(`party_cleanup_queue/${partyId}`).remove();
  } else {
    await db().ref(`party_cleanup_queue/${partyId}`).update({
      status: "party_removed_media_pending",
      updatedAt: Date.now(),
    });
  }

  return {
    partyId,
    lifecycle: "closed",
    cleanupPending: !mediaPurged,
  };
}

/**
 * Idempotent media purge retry for queue entries left after closeParty.
 * Call from a scheduled Function or manual ops tool (Admin SDK).
 */
export async function retryPendingMediaPurges(): Promise<{ processed: number; remaining: number }> {
  const snap = await db().ref("party_cleanup_queue").get();
  if (!snap.exists()) {
    return { processed: 0, remaining: 0 };
  }
  const purgeUrl = process.env.PARTY_MEDIA_PURGE_URL;
  const purgeSecret = process.env.PARTY_MEDIA_PURGE_SECRET;
  if (!purgeUrl || !purgeSecret) {
    throw new HttpsError(
      "failed-precondition",
      "PARTY_MEDIA_PURGE_URL and PARTY_MEDIA_PURGE_SECRET required for retry"
    );
  }

  let processed = 0;
  let remaining = 0;
  const entries = snap.val() as Record<string, { status?: string; attempts?: number; ownerId?: string }>;
  for (const [partyId, entry] of Object.entries(entries || {})) {
    const status = String(entry?.status ?? "");
    if (
      status !== "media_purge_failed" &&
      status !== "party_removed_media_pending" &&
      status !== "pending"
    ) {
      continue;
    }
    const attempts = Number(entry?.attempts ?? 0);
    try {
      const res = await fetch(purgeUrl, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${purgeSecret}`,
          "X-HeartBeatz-Purge": "1",
          "X-Party-Id": partyId,
        },
        body: JSON.stringify({ partyId, ownerId: entry?.ownerId ?? "" }),
      });
      if (res.ok) {
        await db().ref(`party_cleanup_queue/${partyId}`).remove();
        processed++;
      } else {
        remaining++;
        await db().ref(`party_cleanup_queue/${partyId}`).update({
          status: "media_purge_failed",
          lastError: `HTTP ${res.status}`,
          attempts: attempts + 1,
          updatedAt: Date.now(),
        });
      }
    } catch (e) {
      remaining++;
      await db().ref(`party_cleanup_queue/${partyId}`).update({
        status: "media_purge_failed",
        lastError: e instanceof Error ? e.message : "purge_error",
        attempts: attempts + 1,
        updatedAt: Date.now(),
      });
    }
  }
  return { processed, remaining };
}
