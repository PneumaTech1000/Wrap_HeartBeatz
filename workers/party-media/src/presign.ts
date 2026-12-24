import { AwsClient } from "aws4fetch";
import type { Env } from "./env";
import { HttpError } from "./auth";

export function requireR2Configured(env: Env): void {
  if (
    !env.R2_ENDPOINT ||
    !env.R2_BUCKET ||
    !env.R2_ACCESS_KEY_ID ||
    !env.R2_SECRET_ACCESS_KEY
  ) {
    throw new HttpError(503, "r2_not_configured");
  }
}


function aws(env: Env): AwsClient {
  if (!env.R2_ACCESS_KEY_ID || !env.R2_SECRET_ACCESS_KEY) {
    throw new HttpError(500, "r2_credentials_missing");
  }
  if (!env.R2_ENDPOINT || env.R2_ENDPOINT.includes("REPLACE_")) {
    throw new HttpError(500, "r2_endpoint_not_configured");
  }
  return new AwsClient({
    accessKeyId: env.R2_ACCESS_KEY_ID,
    secretAccessKey: env.R2_SECRET_ACCESS_KEY,
    service: "s3",
    region: "auto",
  });
}

function objectUrl(env: Env, objectKey: string): string {
  const endpoint = env.R2_ENDPOINT.replace(/\/$/, "");
  const bucket = env.R2_BUCKET;
  const key = objectKey
    .split("/")
    .map((s) => encodeURIComponent(s))
    .join("/");
  return `${endpoint}/${bucket}/${key}`;
}

function ttlSeconds(env: Env): number {
  const n = parseInt(env.SIGNED_URL_TTL_SECONDS || "3600", 10);
  return Number.isFinite(n) && n > 60 ? n : 3600;
}

export async function presignPut(
  env: Env,
  objectKey: string,
  mimeType: string
): Promise<{ url: string; expiresAtEpochMs: number }> {
  const client = aws(env);
  const expires = ttlSeconds(env);
  const base = objectUrl(env, objectKey);
  const signed = await client.sign(
    `${base}?X-Amz-Expires=${expires}`,
    {
      method: "PUT",
      headers: {
        "Content-Type": mimeType || "application/octet-stream",
      },
      aws: { signQuery: true },
    }
  );
  return {
    url: signed.url,
    expiresAtEpochMs: Date.now() + expires * 1000,
  };
}

export async function presignGet(
  env: Env,
  objectKey: string
): Promise<{ url: string; expiresAtEpochMs: number }> {
  const publicBase = (env.R2_PUBLIC_BASE_URL || "").replace(/\/$/, "");
  if (publicBase) {
    return {
      url: `${publicBase}/${objectKey
        .split("/")
        .map((s) => encodeURIComponent(s))
        .join("/")}`,
      expiresAtEpochMs: 0,
    };
  }
  const client = aws(env);
  const expires = ttlSeconds(env);
  const base = objectUrl(env, objectKey);
  const signed = await client.sign(`${base}?X-Amz-Expires=${expires}`, {
    method: "GET",
    aws: { signQuery: true },
  });
  return {
    url: signed.url,
    expiresAtEpochMs: Date.now() + expires * 1000,
  };
}

export async function presignDelete(
  env: Env,
  objectKey: string
): Promise<{ url: string; expiresAtEpochMs: number }> {
  const client = aws(env);
  const expires = Math.min(ttlSeconds(env), 900);
  const base = objectUrl(env, objectKey);
  const signed = await client.sign(`${base}?X-Amz-Expires=${expires}`, {
    method: "DELETE",
    aws: { signQuery: true },
  });
  return {
    url: signed.url,
    expiresAtEpochMs: Date.now() + expires * 1000,
  };
}

export async function deleteObject(env: Env, objectKey: string): Promise<void> {
  const client = aws(env);
  const res = await client.fetch(objectUrl(env, objectKey), {
    method: "DELETE",
  });
  if (!res.ok && res.status !== 404) {
    throw new HttpError(502, "r2_delete_failed", `status=${res.status}`);
  }
}

export async function listAndDeletePrefix(
  env: Env,
  prefix: string
): Promise<number> {
  requireR2Configured(env);
  const client = aws(env);
  let continuation: string | undefined;
  let deleted = 0;
  let pages = 0;
  const maxPages = 500;

  for (;;) {
    pages++;
    if (pages > maxPages) {
      throw new HttpError(
        502,
        "party_delete_incomplete",
        `exceeded max pages while listing prefix=${prefix}`
      );
    }
    const params = new URLSearchParams({
      "list-type": "2",
      prefix,
      "max-keys": "1000",
    });
    if (continuation) {
      params.set("continuation-token", continuation);
    }
    const listUrl = `${env.R2_ENDPOINT.replace(/\/$/, "")}/${env.R2_BUCKET}?${params}`;
    const listRes = await client.fetch(listUrl, { method: "GET" });
    if (!listRes.ok) {
      throw new HttpError(
        502,
        "party_delete_incomplete",
        `list status=${listRes.status}`
      );
    }
    const xml = await listRes.text();
    const keys = [...xml.matchAll(/<Key>([^<]+)<\/Key>/g)].map((m) =>
      decodeXml(m[1])
    );
    for (const key of keys) {
      try {
        await deleteObject(env, key);
        deleted++;
      } catch (e) {
        throw new HttpError(
          502,
          "party_delete_incomplete",
          `failed deleting key=${key}: ${e instanceof Error ? e.message : "error"}`
        );
      }
    }
    const next = xml.match(/<NextContinuationToken>([^<]+)<\/NextContinuationToken>/);
    const truncated = /<IsTruncated>true<\/IsTruncated>/i.test(xml);
    if (!truncated) break;
    if (!next) {
      throw new HttpError(
        502,
        "party_delete_incomplete",
        "truncated list without continuation token"
      );
    }
    continuation = decodeXml(next[1]);
  }
  return deleted;
}

export function sanitizeObjectKey(hint: string, partyId: string): string {
  const cleaned = hint
    .replace(/\\/g, "/")
    .replace(/\.\./g, "")
    .replace(/[^a-zA-Z0-9/._-]/g, "_");
  const prefix = `parties/${partyId}/`;
  if (cleaned.startsWith(prefix)) return cleaned;
  const leaf = cleaned.split("/").filter(Boolean).pop() || "track.mp3";
  return `${prefix}tracks/${leaf}`;
}