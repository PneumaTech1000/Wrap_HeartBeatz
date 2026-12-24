import type { Env } from "./env";
import { HttpError, requireFirebaseUser, tryPurgeSecret } from "./auth";
import { assertPartyMember, assertPartyOwner } from "./rtdb";
import {
  listAndDeletePrefix,
  presignDelete,
  presignGet,
  presignPut,
  requireR2Configured,
  sanitizeObjectKey,
} from "./presign";

/** Allowed upload MIME types (strict). */
const ALLOWED_MIME = new Set([
  "audio/mpeg",
  "audio/mp4",
  "audio/aac",
  "audio/ogg",
  "audio/wav",
  "audio/x-wav",
  "audio/flac",
]);

/** Max declared content length for upload grants (100 MiB). */
const MAX_UPLOAD_BYTES = 100 * 1024 * 1024;

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return cors(new Response(null, { status: 204 }));
    }

    try {
      const url = new URL(request.url);
      const path = url.pathname.replace(/\/+$/, "") || "/";

      if (request.method === "GET" && path === "/health") {
        const r2Ok = isR2EnvPresent(env);
        return cors(
          json({
            ok: true,
            service: "heartbeatz-party-media",
            r2Configured: r2Ok,
          })
        );
      }

      if (request.method !== "POST") {
        throw new HttpError(405, "method_not_allowed");
      }

      // Fail closed: media routes require R2 credentials.
      requireR2Configured(env);

      const body = await readJson(request);

      // Server-to-server purge may use shared secret (Functions closeParty).
      if (path === "/v1/party-media/delete-party") {
        return cors(await handleDeleteParty(env, request, body));
      }

      const user = await requireFirebaseUser(request, env);

      if (path === "/v1/party-media/upload-grant") {
        return cors(await handleUploadGrant(env, user, body));
      }
      if (path === "/v1/party-media/playable-url") {
        return cors(await handlePlayableUrl(env, user, body));
      }
      if (path === "/v1/party-media/delete-url") {
        return cors(await handleDeleteUrl(env, user, body));
      }

      throw new HttpError(404, "not_found");
    } catch (e) {
      if (e instanceof HttpError) {
        return cors(
          json({ error: e.code, message: e.detail || e.code }, e.status)
        );
      }
      console.error("unhandled", e);
      return cors(json({ error: "internal_error" }, 500));
    }
  },
};

function isR2EnvPresent(env: Env): boolean {
  return Boolean(
    env.R2_ENDPOINT &&
      env.R2_BUCKET &&
      env.R2_ACCESS_KEY_ID &&
      env.R2_SECRET_ACCESS_KEY
  );
}

async function handleUploadGrant(
  env: Env,
  user: { uid: string; token: string },
  body: Record<string, unknown>
): Promise<Response> {
  const partyId = str(body.partyId);
  const trackId = str(body.trackId);
  const objectKeyHint = str(body.objectKeyHint) || `tracks/${trackId}.mp3`;
  const mimeType = (str(body.mimeType) || "audio/mpeg").toLowerCase();
  const contentLength = num(body.contentLength);

  if (!partyId || !trackId) {
    throw new HttpError(400, "partyId_and_trackId_required");
  }
  if (!ALLOWED_MIME.has(mimeType)) {
    throw new HttpError(415, "mime_not_allowed", mimeType);
  }
  if (contentLength != null) {
    if (contentLength <= 0 || contentLength > MAX_UPLOAD_BYTES) {
      throw new HttpError(413, "content_length_out_of_range");
    }
  }

  await assertPartyOwner(env, partyId, user.uid, user.token);

  const objectKey = sanitizeObjectKey(objectKeyHint, partyId);
  if (!objectKey.startsWith(`parties/${partyId}/`)) {
    throw new HttpError(400, "object_key_not_party_scoped");
  }

  const put = await presignPut(env, objectKey, mimeType);
  const get = await presignGet(env, objectKey);
  const del = await presignDelete(env, objectKey);

  return json({
    objectKey,
    storageKey: objectKey,
    uploadUrl: put.url,
    playableUrl: get.url,
    deleteUrl: del.url,
    expiresAtEpochMs: put.expiresAtEpochMs,
    maxBytes: MAX_UPLOAD_BYTES,
  });
}

async function handlePlayableUrl(
  env: Env,
  user: { uid: string; token: string },
  body: Record<string, unknown>
): Promise<Response> {
  const objectKey = str(body.objectKey);
  if (!objectKey) throw new HttpError(400, "objectKey_required");
  const partyId = partyIdFromKey(objectKey);
  if (!partyId) throw new HttpError(400, "invalid_object_key");
  await assertPartyMember(env, partyId, user.uid, user.token);
  const get = await presignGet(env, objectKey);
  return json({
    playableUrl: get.url,
    expiresAtEpochMs: get.expiresAtEpochMs,
    objectKey,
  });
}

async function handleDeleteUrl(
  env: Env,
  user: { uid: string; token: string },
  body: Record<string, unknown>
): Promise<Response> {
  const objectKey = str(body.objectKey);
  if (!objectKey) throw new HttpError(400, "objectKey_required");
  const partyId = partyIdFromKey(objectKey);
  if (!partyId) throw new HttpError(400, "invalid_object_key");
  await assertPartyOwner(env, partyId, user.uid, user.token);
  const del = await presignDelete(env, objectKey);
  return json({ deleteUrl: del.url, expiresAtEpochMs: del.expiresAtEpochMs });
}

/**
 * Purge all objects under parties/{partyId}/.
 * Incomplete listing/deletion surfaces as HTTP 502 so closeParty can retry.
 */
async function handleDeleteParty(
  env: Env,
  request: Request,
  body: Record<string, unknown>
): Promise<Response> {
  const partyId = str(body.partyId);
  if (!partyId) throw new HttpError(400, "partyId_required");

  const purge = tryPurgeSecret(request, env);
  if (purge) {
    // Shared-secret path (Cloud Functions). Optional header hint must match body.
    if (purge.partyIdHint && purge.partyIdHint !== partyId) {
      throw new HttpError(400, "party_id_mismatch");
    }
  } else {
    const user = await requireFirebaseUser(request, env);
    await assertPartyOwner(env, partyId, user.uid, user.token);
  }

  const prefix = `parties/${partyId}/`;
  try {
    const deletedCount = await listAndDeletePrefix(env, prefix);
    return json({ deletedCount, partyId, complete: true });
  } catch (e) {
    if (e instanceof HttpError) throw e;
    console.error("delete-party incomplete", e);
    throw new HttpError(
      502,
      "party_delete_incomplete",
      e instanceof Error ? e.message : "purge_failed"
    );
  }
}

function partyIdFromKey(objectKey: string): string | null {
  const m = objectKey.match(/^parties\/([^/]+)\//);
  return m ? m[1] : null;
}

function str(v: unknown): string {
  return typeof v === "string" ? v.trim() : "";
}

function num(v: unknown): number | null {
  if (typeof v === "number" && Number.isFinite(v)) return v;
  if (typeof v === "string" && v.trim() !== "") {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

async function readJson(request: Request): Promise<Record<string, unknown>> {
  try {
    const v = await request.json();
    if (v && typeof v === "object" && !Array.isArray(v)) {
      return v as Record<string, unknown>;
    }
  } catch {
    /* empty body */
  }
  return {};
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8" },
  });
}

function cors(res: Response): Response {
  const headers = new Headers(res.headers);
  headers.set("Access-Control-Allow-Origin", "*");
  headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  headers.set(
    "Access-Control-Allow-Headers",
    "Authorization, Content-Type"
  );
  return new Response(res.body, { status: res.status, headers });
}
