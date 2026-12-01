# Firebase Realtime Database rules (HeartBeatz)

**P0 security model — membership authorization, not auth alone.**

Paste `firebase.rules` into the Firebase console (Realtime Database → Rules).

## Principles

1. Default deny at root.
2. **`/parties/{id}`** is readable only by **owner** or **members/{uid}**.
3. **Create party** requires `ownerId === auth.uid` (and matching `partyId`).
4. **PIN** is never listed on discovery; guests prove PIN via `members/{uid}.joinPin` (rules compare to `parties/{id}.pin`).
5. **Sync / venue / mediaIndex** writes are **host-only**; reads are party actors.
6. **WebRTC / Live Lock signaling** requires party membership (or owner).
7. **`/party_discovery`** is the only broad authenticated list (partyId, name, ownerId, timestamp, passwordProtected).

## Client obligations

| Action | Client behavior |
|--------|-----------------|
| Create | Write full party under `/parties/{id}` + public card under `/party_discovery/{id}` |
| Stop host | Remove both nodes |
| Discover | Listen to `/party_discovery` ordered by `timestamp` |
| Join | Write `members/{uid}` **first** (with `joinPin`), then `authenticatedUsers/{uid}` |

## Emulator tests (recommended next)

- Unauthenticated: no party read
- Authenticated non-member: no private party read
- Create with wrong ownerId: denied
- Guest wrong PIN: members write denied
- Guest correct PIN: members write allowed
- Non-member: webrtc_signaling denied

## Deploy

```bash
firebase deploy --only database
```
