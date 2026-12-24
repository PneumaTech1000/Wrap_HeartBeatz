# Phase 6 — CI / release discipline

**Status:** Workflows and gates added

## Jobs (`.github/workflows/android-ci.yml`)

| Job | Gate |
|-----|------|
| `android` | `:app:testDebugUnitTest`, `:lib:Sound_Engine:assembleDebug`, `:app:assembleDebug` |
| `functions` | `npm run lint` + `npm run build` |
| `worker` | `npm run typecheck` |
| `rules` | `firebase.rules` JSON + emulator `emulators:exec` smoke — **fails if emulator down** |

## Scripts

- `scripts/rules-emulator-smoke.mjs` — requires `FIREBASE_DATABASE_EMULATOR_HOST`; no silent skip

## Manual release matrix (not automated)

- Physical-device playback + multi-device party create/join/leave/close
- Staging Functions + Worker + rules cutover checklist (`PRODUCTION_REMEDIATION_PLAN.md`)

## Not claimed

- Full `@firebase/rules-unit-testing` allow/deny matrix automation (matrix is documented in Phase 3; expand tests over time)
- ThreadSanitizer native host job (optional follow-up)
