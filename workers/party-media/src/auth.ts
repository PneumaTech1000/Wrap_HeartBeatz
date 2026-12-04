import { createRemoteJWKSet, jwtVerify, JWTPayload } from "jose";
import type { Env } from "./env";

const googleJwks = createRemoteJWKSet(
  new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com")
);

export interface AuthedUser {
  uid: string;
  token: string;
  payload: JWTPayload;
}

export async function requireFirebaseUser(
  request: Request,
  env: Env
): Promise<AuthedUser> {
  const header = request.headers.get("Authorization") || "";
  if (!header.startsWith("Bearer ")) {
    throw new HttpError(401, "missing_bearer_token");
  }
  const token = header.slice("Bearer ".length).trim();
  if (!token) {
    throw new HttpError(401, "empty_bearer_token");
  }

  const projectId = env.FIREBASE_PROJECT_ID;
  if (!projectId) {
    throw new HttpError(500, "firebase_project_not_configured");
  }

  try {
    const { payload } = await jwtVerify(token, googleJwks, {
      issuer: `https://securetoken.google.com/${projectId}`,
      audience: projectId,
    });
    const uid = typeof payload.sub === "string" ? payload.sub : "";
    if (!uid) {
      throw new HttpError(401, "token_missing_sub");
    }
    return { uid, token, payload };
  } catch (e) {
    if (e instanceof HttpError) throw e;
    throw new HttpError(401, "invalid_firebase_token");
  }
}

export class HttpError extends Error {
  constructor(
    public readonly status: number,
    public readonly code: string,
    public readonly detail?: string
  ) {
    super(code);
  }
}
