# Reviewer P0 remediation (post Phase 6)

**Date:** 2026-12-24  
**Response to static review of `76f1377`**

## Verdict on the review

The review is **authentic and production-conscious**. The three P0 items are real defects, not style nits:

1. Overlapping RTDB `update()` paths in `createParty`  
2. Rules vs Android listener path mismatch (parent / `members` list)  
3. Custom token ≠ ID token for Worker purge  

Agreed priority order: fix those before more features.

## Fixes applied

### P0-1 Overlapping createParty update

`createParty` now writes a **complete party tree** to `parties/{partyId}` in one value (members, authenticatedUsers, sync, venue nested).  
`party_discovery` and `party_secrets` remain separate non-overlapping root paths in the same multi-location update.

### P0-2 RTDB read permissions

- `$partyId` **`.read`** granted to owner or member (secrets remain under `/party_secrets`, outside this tree).  
- **`members`** collection **`.read`** for owner/member so `PartyMemberRoster` child listeners work.  
- Client **writes** to members / secrets / discovery still denied.

### P0-3 Worker purge auth + recoverable cleanup

- Functions use **`PARTY_MEDIA_PURGE_SECRET`** bearer + `X-HeartBeatz-Purge` (not Firebase custom tokens).  
- Worker accepts shared-secret purge **or** Firebase ID token owner path.  
- `closeParty` no longer clears `party_cleanup_queue` when the party node is already gone if cleanup is pending.  
- `retryPendingMediaPurges` + callable `retryPendingMediaPurgesFn` for queue recovery.

## Ops

Set the same secret on Functions and Worker:

```bash
# Worker secret
npx wrangler secret put PARTY_MEDIA_PURGE_SECRET

# Functions env
firebase functions:secrets:set PARTY_MEDIA_PURGE_SECRET
# and PARTY_MEDIA_PURGE_URL=https://<worker>/v1/party-media/delete-party
```

## Still open (P1 — next pass)

- `kickGuest` / `transferHost` → Functions  
- Presence schema + listener cleanup  
- DSP param honesty (exciter freq, limiter release, ngDuck)  
- Stronger triple-buffer memory ordering  
- Enforce upload size at storage boundary  
