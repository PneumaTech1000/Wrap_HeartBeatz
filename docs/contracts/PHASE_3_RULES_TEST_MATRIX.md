# Phase 3 — RTDB rules allow/deny matrix

Run against the Firebase emulator with `firebase.rules` loaded.  
Admin SDK paths are **out of band** (Functions); these cases are **client** auth.

| # | Actor | Operation | Expected |
|---|--------|-----------|----------|
| 1 | Unauthenticated | read `/parties/{id}/sync` | DENY |
| 2 | Auth, non-member | read `/parties/{id}/sync` | DENY |
| 3 | Member | read `/parties/{id}/sync` | ALLOW |
| 4 | Member | write `/parties/{id}/sync` | DENY |
| 5 | Owner | write `/parties/{id}/sync` | ALLOW |
| 6 | Any client | read `/party_secrets/{id}` | DENY |
| 7 | Owner client | write `/party_secrets/{id}` | DENY |
| 8 | Any client | write `/parties/{id}/members/{uid}` | DENY |
| 9 | Any client | write `/parties/{id}/authenticatedUsers/{uid}` | DENY |
| 10 | Any client | write `/party_discovery/{id}` | DENY |
| 11 | Member | create queue item `status=pending`, `suggestedByUid=self` | ALLOW |
| 12 | Member | create queue item `status=approved` | DENY |
| 13 | Owner | update/delete queue item | ALLOW |
| 14 | Member | create chat with `senderId=self` | ALLOW |
| 15 | Member | delete other user's chat | DENY |
| 16 | Owner | delete any chat | ALLOW |
| 17 | Auth | read `/party_discovery/{id}` | ALLOW |
| 18 | User A | read `/presence/{userB}` | DENY |
| 19 | User A | write `/presence/{userA}` | ALLOW |
| 20 | Client | write `/parties/{id}/live_lock/session` | DENY |

**CI:** fail the job if the emulator is required and not running (no silent skip).
