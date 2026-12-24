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


## Publishing the GitHub Actions workflow

GitHub rejected pushing `.github/workflows/android-ci.yml` with a PAT that lacks the **`workflow`** scope.

To enable CI on GitHub:

1. Create a classic PAT with **`repo` + `workflow`** scopes (or use fine-grained token with Workflows write).
2. Copy `docs/contracts/CI_WORKFLOW.yml` to `.github/workflows/android-ci.yml`.
3. Commit and push, or paste the file in the GitHub UI.

Until then, run gates locally:

```bash
./gradlew :app:testDebugUnitTest :lib:Sound_Engine:assembleDebug :app:assembleDebug
cd functions && npm i && npm run lint && npm run build
cd workers/party-media && npm i && npm run typecheck
node -e "JSON.parse(require('fs').readFileSync('firebase.rules','utf8'))"
firebase emulators:exec --only database --project demo-heartbeatz "node scripts/rules-emulator-smoke.mjs"
```

## Publishing the GitHub Actions workflow

GitHub rejected pushing `.github/workflows/android-ci.yml` with a PAT that lacks the **`workflow`** scope.

To enable CI on GitHub:

1. Create a classic PAT with **`repo` + `workflow`** scopes (or fine-grained token with Workflows write).
2. Copy `docs/contracts/CI_WORKFLOW.yml` → `.github/workflows/android-ci.yml`.
3. Commit and push with that token, or add the file via the GitHub web UI.

Until then, run gates locally:

```bash
./gradlew :app:testDebugUnitTest :lib:Sound_Engine:assembleDebug :app:assembleDebug
cd functions && npm i && npm run lint && npm run build
cd workers/party-media && npm i && npm run typecheck
node -e "JSON.parse(require('fs').readFileSync('firebase.rules','utf8'))"
firebase emulators:exec --only database --project demo-heartbeatz "node scripts/rules-emulator-smoke.mjs"
```
