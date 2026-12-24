# Phase 2 (Workstream B) — Backend party lifecycle

**Status:** Functions package implemented — deploy & emulator tests pending (ops)

## Delivered

| Component | Path |
|-----------|------|
| Cloud Functions (TypeScript) | `functions/src/` |
| PIN scrypt verifier | `functions/src/pin.ts` |
| Join rate limit | `functions/src/rateLimit.ts` |
| create / join / leave / remove / close | `functions/src/partyLifecycle.ts` |
| Exports | `createPartyFn`, `joinPartyFn`, `leavePartyFn`, `removeMemberFn`, `closePartyFn` |
| Android callable client (not wired to repo yet) | `PartyCloudFunctions.java` |
| firebase.json functions + emulators | updated |

## Close saga

`active` → set `lifecycle=closing` → enqueue `party_cleanup_queue` → optional Worker purge → delete discovery/secrets/party → leave queue if media purge pending.

## Not in this phase (Phase 3+)

- Wiring `EnhancedFirebasePartyHostRepository` to `PartyCloudFunctions`
- Deploying production least-privilege RTDB rules
- Staging project creation (human)

## Deploy checklist

1. `cd functions && npm install && npm run build`
2. Deploy to **staging** Firebase project
3. Emulator allow/deny + callable smoke tests
4. Then Phase 3 Android migration
