/**
 * Smoke check that the Database emulator is up and firebase.rules loaded.
 * Invoked under: firebase emulators:exec --only database ...
 * Fails hard if FIREBASE_DATABASE_EMULATOR_HOST is missing (no silent skip).
 */
import { readFileSync } from "fs";

const host = process.env.FIREBASE_DATABASE_EMULATOR_HOST;
if (!host) {
  console.error(
    "FIREBASE_DATABASE_EMULATOR_HOST is not set. Rules emulator did not start."
  );
  process.exit(1);
}

const rules = readFileSync("firebase.rules", "utf8");
JSON.parse(rules);

// Basic structural checks matching Phase 3 least-privilege intent
const requiredSnippets = [
  '".read": false',
  '".write": false',
  "party_secrets",
  "party_discovery",
  "authenticatedUsers",
];
for (const s of requiredSnippets) {
  if (!rules.includes(s)) {
    console.error(`firebase.rules missing expected fragment: ${s}`);
    process.exit(1);
  }
}

console.log(`Rules smoke OK (emulator host=${host})`);
