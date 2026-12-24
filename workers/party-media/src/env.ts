export interface Env {
  /** Shared secret for Functions → Worker party media purge (not a Firebase token). */
  PARTY_MEDIA_PURGE_SECRET?: string;
  FIREBASE_PROJECT_ID: string;
  FIREBASE_DATABASE_HOST: string;
  R2_BUCKET: string;
  R2_ENDPOINT: string;
  R2_PUBLIC_BASE_URL: string;
  SIGNED_URL_TTL_SECONDS: string;
  R2_ACCESS_KEY_ID: string;
  R2_SECRET_ACCESS_KEY: string;
}
