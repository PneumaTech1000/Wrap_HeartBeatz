import * as admin from "firebase-admin";
import { onCall, HttpsError } from "firebase-functions/v2/https";
import { setGlobalOptions } from "firebase-functions/v2";
import {
  closeParty,
  createParty,
  retryPendingMediaPurges,
  joinParty,
  leaveParty,
  removeMember,
} from "./partyLifecycle";

admin.initializeApp();

setGlobalOptions({
  region: "us-central1",
  maxInstances: 20,
});

function authFromRequest(request: { auth?: { uid: string } }) {
  return request.auth;
}

export const createPartyFn = onCall({ enforceAppCheck: false }, async (request) => {
  try {
    return await createParty(authFromRequest(request), request.data ?? {});
  } catch (e) {
    if (e instanceof HttpsError) throw e;
    console.error("createParty failed", e);
    throw new HttpsError("internal", "createParty failed.");
  }
});

export const joinPartyFn = onCall({ enforceAppCheck: false }, async (request) => {
  try {
    return await joinParty(authFromRequest(request), request.data ?? {});
  } catch (e) {
    if (e instanceof HttpsError) throw e;
    console.error("joinParty failed", e);
    throw new HttpsError("internal", "joinParty failed.");
  }
});

export const leavePartyFn = onCall({ enforceAppCheck: false }, async (request) => {
  try {
    return await leaveParty(authFromRequest(request), request.data ?? {});
  } catch (e) {
    if (e instanceof HttpsError) throw e;
    console.error("leaveParty failed", e);
    throw new HttpsError("internal", "leaveParty failed.");
  }
});

export const removeMemberFn = onCall({ enforceAppCheck: false }, async (request) => {
  try {
    return await removeMember(authFromRequest(request), request.data ?? {});
  } catch (e) {
    if (e instanceof HttpsError) throw e;
    console.error("removeMember failed", e);
    throw new HttpsError("internal", "removeMember failed.");
  }
});

export const closePartyFn = onCall({ enforceAppCheck: false }, async (request) => {
  try {
    return await closeParty(authFromRequest(request), request.data ?? {});
  } catch (e) {
    if (e instanceof HttpsError) throw e;
    console.error("closeParty failed", e);
    throw new HttpsError("internal", "closeParty failed.");
  }
});

export const retryPendingMediaPurgesFn = onCall({ enforceAppCheck: false }, async (request) => {
  try {
    // Restrict to authenticated callers; production should also check admin custom claims.
    if (!request.auth?.uid) {
      throw new HttpsError("unauthenticated", "Sign in required.");
    }
    return await retryPendingMediaPurges();
  } catch (e) {
    if (e instanceof HttpsError) throw e;
    console.error("retryPendingMediaPurges failed", e);
    throw new HttpsError("internal", "retryPendingMediaPurges failed.");
  }
});
