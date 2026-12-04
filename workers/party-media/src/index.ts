import type { Env } from "./env";
import { HttpError, requireFirebaseUser } from "./auth";
import { assertPartyMember, assertPartyOwner } from "./rtdb";
import {
  listAndDeletePrefix,
  presignDelete,
  presignGet,
  presignPut,
  sanitizeObjectKey,
} from "./presign";

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return cors(new Response(null, { status: 204 }));
    }

    try {
      const url = new URL(request.url);
      const path = url.pathname.replace(/\/+$/, "") || "/";

      if (request.method === "GET" && path === "/health") {
        return cors(json({ ok: true, service: "heartbeatz-party-media" }));
      }

      if (request.method !== "POST") {
        throw new HttpError(405, "method_not_allowed");
      }

      const user = await requireFirebaseUser(request, env);
      const body = await readJson(request);

      if (path === "/v1/party-media/upload-grant") {
        return cors(await handleUploadGrant(env, user, body));
      }
      if (path === "/v1/party-media/playable-url") {
        return cors(await handlePlayableUrl(env, user, body));
      }
      if (path === "/v1/party-media/delete-url") {
        return cors(await handleDeleteUrl(env, user, body));
      }
      if (path === "/v1/party-media/delete-party") {
        return cors(await handleDeleteParty(env, user, body));
      }

      throw new HttpError(404, "not_found");
    } catch (e) {
      if (e instanceof HttpError) {
        return cors(
          json(
            { error: e.code, message: e.detail || e.code },
            e.status
          )
        );
      }
      console.error("unhandled", e);
      return cors(json({ error: "internal_error" }, 500));
    }
  },
};

async function handleUploadGrant(
  env: Env,
  user: { uid: string; token: string },
  body: Record<string, unknown>
): Promise<Response> {
  const partyId = str(body.partyId);
  const trackId = str(body.trackId);
  const objectKeyHint = str(body.objectKeyHint) || `tracks/${trackId}.mp3`;
  const mimeType = str(body.mimeType) || "audio/mpeg";
  if (!partyId || !trackId) {
    throw new HttpError(400, "partyId_and_trackId_required");
  }
  await assertPartyOwner(env, partyId, user.uid, user.token);

  const objectKey = sanitizeObjectKey(objectKeyHint, partyId);
  const put = await presignPut(env, objectKey, mimeType);
  const get = await presignGet(env, objectKey);
  const del = await presignDelete(env, objectKey);

  return json({
    objectKey,
    uploadUrl: put.url,
    playableUrl: get.url,
    deleteUrl: del.url,
    expiresAtEpochMs: put.expiresAtEpochMs,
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
  return json({ playableUrl: get.url, expiresAtEpochMs: get.expiresAtEpochMs });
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

async function handleDeleteParty(
  env: Env,
  user: { uid: string; token: string },
  body: Record<string, unknown>
): Promise<Response> {
  const partyId = str(body.partyId);
  if (!partyId) throw new HttpError(400, "partyId_required");
  await assertPartyOwner(env, partyId, user.uid, user.token);
  const prefix = `parties/${partyId}/`;
  const deletedCount = await listAndDeletePrefix(env, prefix);
  return json({ deletedCount });
}

function partyIdFromKey(objectKey: string): string | null {
  const m = objectKey.match(/^parties\/([^/]+)\//);
  return m ? m[1] : null;
}

function str(v: unknown): string {
  return typeof v === "string" ? v.trim() : "";
}

async function readJson(request: Request): Promise<Record<string, unknown>> {
  try {
    const data = await request.json();
    if (data && typeof data === "object" && !Array.isArray(data)) {
      return data as Record<string, unknown>;
    }
    return {};
  } catch {
    throw new HttpError(400, "invalid_json");
  }
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}

function cors(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set("Access-Control-Allow-Origin", "*");
  headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  headers.set(
    "Access-Control-Allow-Headers",
    "Authorization, Content-Type, Accept"
  );
  return new Response(response.body, {
    status: response.status,
    statusText: response.statusText,
    headers,
  });
}
