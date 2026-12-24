# Phase 3 — Android migration + least-privilege rules

**Status:** Client lifecycle wired to Cloud Functions; rules tightened in repo

## Done

| Item | Notes |
|------|--------|
| `createParty` | `PartyCloudFunctions.createParty` — no client multi-path / secrets write |
| `joinParty` | `joinPartyFn` — no client members / authenticatedUsers write |
| `leaveParty` | `leavePartyFn` |
| `stopHosting` | `closePartyFn` + local bridge/media cleanup hooks |
| `firebase.rules` | No parent cascade read; secrets/members/discovery client-denied |
| Test matrix doc | `PHASE_3_RULES_TEST_MATRIX.md` |

## Ops still required

1. Deploy Functions to **staging** (`functions/`).
2. Publish `firebase.rules` to **staging** Console (not production until matrix green).
3. Run emulator matrix; wire CI to fail if emulator missing.
4. Smoke-test create → join → play → leave/close on devices against staging.

## Compatibility

Old app builds that still write members/secrets will **fail** against these rules — intentional. Force upgrade messaging on production cutover.
