# HeartBeatz party lifecycle Functions (Phase 2)

Callable HTTPS functions (region `us-central1`):

| Export | Client name | Purpose |
|--------|-------------|---------|
| `createPartyFn` | create party | Party + optional PIN verifier + discovery + owner membership |
| `joinPartyFn` | join | Rate-limited PIN verify; members without storing PIN |
| `leavePartyFn` | leave | Non-owner leave |
| `removeMemberFn` | moderate | Owner removes member |
| `closePartyFn` | close | Saga: `closing` → media purge hook → strip discovery/secrets/party |

## Setup

```bash
cd functions
npm install
npm run build
firebase deploy --only functions --project YOUR_STAGING_PROJECT
```

Optional env for close-time media purge:

```bash
firebase functions:config:set party.media_purge_url="https://YOUR_WORKER/v1/party-media/delete-party"
```

Or set `PARTY_MEDIA_PURGE_URL` in the Functions runtime environment (v2 params / secrets).

## Security notes

- PIN is never written to RTDB in plaintext; only `pinVerifier` + `pinAlgo` under `/party_secrets`.
- Clients must **not** write `members`, `authenticatedUsers`, or `party_secrets` (Phase 3 rules).
- Admin SDK bypasses RTDB rules — every handler re-checks `auth.uid` and party ownership/lifecycle.
- Join attempts are limited via `/party_rate_limits/{partyId}/{uid}` (8 / 15 minutes).

## Emulator

```bash
firebase emulators:start --only functions,database
```

Point the Android app at the emulator before Phase 3 cutover.
