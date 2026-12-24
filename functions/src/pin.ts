import { createHash, randomBytes, scryptSync, timingSafeEqual } from "crypto";

/** Algorithm id stored on party_secrets.pinAlgo */
export const PIN_ALGO = "scrypt-N16384-r8-p1-dk32";

const SCRYPT_N = 16384;
const SCRYPT_R = 8;
const SCRYPT_P = 1;
const KEY_LEN = 32;
const SALT_LEN = 16;

/**
 * Derive a verifier for a short party PIN.
 * Format: base64(salt) + "$" + base64(derivedKey)
 * Never log the PIN or the derived key in production logs.
 */
export function hashPin(pin: string): string {
  const normalized = normalizePin(pin);
  const salt = randomBytes(SALT_LEN);
  const derived = scryptSync(normalized, salt, KEY_LEN, {
    N: SCRYPT_N,
    r: SCRYPT_R,
    p: SCRYPT_P,
  });
  return `${salt.toString("base64")}$${derived.toString("base64")}`;
}

export function verifyPin(pin: string, verifier: string): boolean {
  if (!verifier || typeof verifier !== "string") return false;
  const parts = verifier.split("$");
  if (parts.length !== 2) return false;
  let salt: Buffer;
  let expected: Buffer;
  try {
    salt = Buffer.from(parts[0], "base64");
    expected = Buffer.from(parts[1], "base64");
  } catch {
    return false;
  }
  if (salt.length !== SALT_LEN || expected.length !== KEY_LEN) return false;
  const normalized = normalizePin(pin);
  const actual = scryptSync(normalized, salt, KEY_LEN, {
    N: SCRYPT_N,
    r: SCRYPT_R,
    p: SCRYPT_P,
  });
  if (actual.length !== expected.length) return false;
  return timingSafeEqual(actual, expected);
}

export function normalizePin(pin: string): string {
  return String(pin ?? "").trim();
}

export function isValidPinFormat(pin: string): boolean {
  const n = normalizePin(pin);
  // 4–12 digits preferred for party UX; allow alphanumeric up to 12
  if (n.length < 4 || n.length > 12) return false;
  return /^[0-9A-Za-z]+$/.test(n);
}

/** Fingerprint for rate-limit keys without storing the PIN. */
export function pinAttemptFingerprint(partyId: string, uid: string): string {
  return createHash("sha256").update(`${partyId}:${uid}`).digest("hex").slice(0, 32);
}
