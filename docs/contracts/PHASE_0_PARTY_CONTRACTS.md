# Phase 0 — Party Data Contracts & Migration Policy

**Status:** COMPLETE (contracts frozen for implementation)  
**Baseline commit inspected:** `99fdd2b` (`main`)  
**Date:** 2026-12-24  
**Scope:** Canonical schemas, authority, Cloud Function APIs, legacy inventory, migration, compatibility.  
**Non-scope:** Shipping production RTDB rules or rewriting Android in this phase.

---

## 1. Trust model (invariant)

```
Authenticated user  ≠  Party member  ≠  Party owner
```

Firebase Authentication establishes **identity only**.  
Party membership and ownership are established only by **backend-controlled** writes (Cloud Functions using Admin SDK), except where this contract explicitly allows **host/member client** writes to operational children (`sync`, queue suggest/moderate, chat, signaling).

| Operation | Authority |
|-----------|-----------|
| Create party + secret verifier + discovery | Cloud Function `createParty` |
| Join (PIN or open) + membership | Cloud Function `joinParty` |
| Leave / remove member | Cloud Function `leaveParty` / `removeMember` |
| Close party (saga) | Cloud Function `closeParty` |
| `party_secrets` | Backend only — **no client read** (including owner app) |
| `sync` | Owner client |
| Queue item create `pending` | Member client |
| Queue moderate / order / delete | Owner client |
| `mediaIndex` | Owner client or backend-authorized upload completion |
| Chat message | Member create/delete-own; owner moderate |
| WebRTC / live_lock **signal** | Member, sender-bound |
| `live_lock/session` | **Backend only** until schema is opened (v1: empty / unused by clients) |
| Presence | Self only (v1) |
| User profile | Self only (v1) |

---

## 2. Root paths

| Path | Client read | Client write |
|------|-------------|--------------|
| `/parties/{partyId}/…` | Members/owner per child rules | Per child (see schemas) |
| `/party_secrets/{partyId}` | **None** | **None** (Admin only) |
| `/party_discovery/{partyId}` | Any authenticated | **None** (Admin only) |
| `/presence/{uid}` | Self | Self |
| `/users/{uid}` | Self (v1) | Self |

---

## 3. Canonical schemas

Optional fields are **omitted when absent** (RTDB does not store JSON `null`).

Where useful, parties include:

```text
schemaVersion: 1
lifecycle: "creating" | "active" | "closing" | "closed"
```

### 3.1 Party metadata (`/parties/{partyId}`)

| Field | Type | Required | Read | Write | Mutable |
|-------|------|----------|------|-------|---------|
| `schemaVersion` | number | yes (new) | members | backend | no (bump via backend only) |
| `lifecycle` | string | yes (new) | members | backend | yes (backend saga) |
| `partyId` | string (= key) | yes | members | backend | no |
| `partyName` | string 1–100 | yes | members | owner | yes |
| `ownerId` | string | yes | members | backend | **no** (transfer = dedicated backend op, not v1) |
| `timestamp` | number | yes | members | backend | no |
| `passwordProtected` | boolean | yes | members | owner | yes |
| `pin` | — | — | **forbidden** | **forbidden** | — |
| `ipAddress` / `port` | — | — | **forbidden on party root** | **forbidden** | use `venue` if LAN needed |

### 3.2 Members (`/parties/{partyId}/members/{uid}`)

**Canonical member identity field: `uid` (must equal key).**  
Legacy `userId` is **not** written by new clients/backends.

| Field | Type | Required | Read | Write | Mutable |
|-------|------|----------|------|-------|---------|
| `uid` | string (= key) | yes | members | backend | no |
| `displayName` | string 1–80 | yes | members | backend | yes (backend/profile sync) |
| `role` | `"owner"` \| `"member"` | yes | members | backend | **no** from client |
| `joinedAt` | number | yes | members | backend | no |
| `joinPin` | — | — | **forbidden** | **forbidden** | never store |

### 3.3 Authenticated users (`/parties/{partyId}/authenticatedUsers/{uid}`)

Backend-only. Value: `true` (or `{ "at": number }` if needed later).  
Always created/removed **together** with `members/{uid}`.  
**Not** a second client-writable membership source.

### 3.4 Secrets (`/party_secrets/{partyId}`)

| Field | Type | Notes |
|-------|------|--------|
| `ownerId` | string | Must match party owner |
| `pinVerifier` | string | **Not** plaintext PIN — slow hash / verifier for short PIN |
| `pinAlgo` | string | e.g. `"scrypt"` / documented algo id |
| `updatedAt` | number | |

**No Android client may read or write this path.**

### 3.5 Discovery (`/party_discovery/{partyId}`)

Public-to-authenticated projection only:

| Field | Type |
|-------|------|
| `partyId` | string (= key) |
| `partyName` | string |
| `ownerId` | string |
| `timestamp` | number |
| `passwordProtected` | boolean |
| `memberCount` | number ≥ 0 |

**Must not** include PIN, IP, port, tokens, or media URLs.

### 3.6 Playback sync (`/parties/{partyId}/sync`) — owner write, members read

Aligned with `PartyPlaybackSync` (app) + production rules field set:

| Field | Type | Notes |
|-------|------|--------|
| `updatedAt` | number / server timestamp | required on write |
| `isPlaying` | boolean | optional |
| `positionMs` | number ≥ 0 | diagnostic sample |
| `targetPositionMs` | number ≥ 0 | optional arm helper |
| `lookaheadMs` | number ≥ 0 | optional |
| `durationMs` | number ≥ 0 | optional |
| `trackId` | string ≤ 128 | optional |
| `objectKey` | string ≤ 512 | optional; prefer over free-form trust of URL |
| `storageKey` | string ≤ 512 | optional; **canonical party-scoped key** when present |
| `mediaUrl` | string ≤ 4096 | optional; **not** an authorization credential |
| `lanMediaUrl` | string ≤ 4096 | optional Venue helper |
| `title` / `artist` / `album` | string ≤ 200 | optional |
| `scheduleId` | number or string ≤ 128 | schedule identity |
| `epochMediaMs` | number ≥ 0 | SET timeline |
| `epochServerMs` | number ≥ 0 | SET timeline |
| `hostMonoMs` / `targetHostMonoMs` | number | host-local diagnostics; optional in RTDB |

Unknown children rejected under production rules (`$other`).

### 3.7 Queue (`/parties/{partyId}/queue/{itemId}`)

| Field | Type | Create (member) | Moderate (owner) |
|-------|------|-----------------|------------------|
| `id` | string (= key) | required | immutable |
| `trackId` | string | required | immutable preferred |
| `title` | string | required | |
| `artist` | string | optional | |
| `durationMs` | number ≥ 0 | optional | |
| `status` | `pending` \| `approved` \| `rejected` | **must be `pending`** | owner may change |
| `suggestedByUid` | string | must = auth.uid | immutable |
| `order` | number ≥ 0 | optional | owner |
| `createdAt` | number | required | immutable |

### 3.8 Media index (`/parties/{partyId}/mediaIndex/{trackId}`)

| Field | Type | Constraints |
|-------|------|-------------|
| `trackId` | string (= key) | |
| `storageKey` | string | party-scoped canonical key |
| `objectKey` | string | may equal storageKey |
| `mimeType` | string | allowlist: `audio/mpeg`, `audio/mp4`, `audio/aac`, `audio/ogg`, `audio/wav` |
| `sizeBytes` | number | 1 … 104857600 (100 MiB metadata cap; Worker may be stricter) |
| `uploadedBy` | string | uid |
| `createdAt` | number | |

Worker independently validates object, MIME, size, and key prefix.

### 3.9 Venue (`/parties/{partyId}/venue`)

#### Allowed `venue.mode` values (frozen)

| Mode | Meaning | v1 client |
|------|---------|-----------|
| `cloud_url` | Guests play via Worker/R2 (or equivalent) presigned/cloud URLs | **Supported** |
| `lan_http` | Optional LAN HTTP assist (`VenueCoordinator` / NanoHTTPD) | **Optional / experimental** — may be published by host when LAN server binds |
| `off` | No venue assist | Default when unset |

**v1 production default:** `cloud_url` (or omit mode and treat as cloud).  
LAN fields (`ip`, `port`, `baseUrl`, `accessToken`) are only meaningful for `lan_http` and must not appear under discovery.

Representative object:

```json
{
  "mode": "cloud_url",
  "updatedAt": 1766246401000
}
```

LAN example (optional):

```json
{
  "mode": "lan_http",
  "enabled": true,
  "ip": "192.168.1.20",
  "port": 18765,
  "baseUrl": "http://192.168.1.20:18765",
  "accessToken": "opaque-party-token",
  "updatedAt": 1766246401000
}
```

### 3.10 Chat (`/parties/{partyId}/chat/{messageId}`) — v1 plain text only

| Field | Type |
|-------|------|
| `messageId` | string (= key) |
| `senderId` | string (= auth.uid on create) |
| `text` | string 1–1000 |
| `createdAt` | number |
| `displayName` | string ≤ 80 optional |

No images/attachments in v1.

### 3.11 WebRTC signaling (`/parties/{partyId}/webrtc_signaling/{messageId}`)

| Field | Type |
|-------|------|
| `senderId` | string = auth.uid |
| `type` | string 1–64 |
| `payload` | string ≤ 16384 |
| `timestamp` | number optional |

Create + delete-own (owner may delete). Prefer no in-place edit.

### 3.12 Live Lock

#### `live_lock/session` — **v1 decision: backend-only, no client schema**

**Decision:** HeartBeatz **has not frozen** a production `live_lock/session` payload. Client writes remain **denied**.  
If Live Lock room metadata is needed later, publish a sample object and reopen owner/backend write with validation.

#### `live_lock/signal/{msgId}`

| Field | Type |
|-------|------|
| `from` | string = auth.uid |
| `type` | string 1–64 |
| `payload` | string ≤ 16384 optional |
| `timestamp` | number optional |

### 3.13 Presence (`/presence/{uid}`)

| Field | Type |
|-------|------|
| `uid` | string (= key) |
| `state` | `online` \| `offline` \| `away` |
| `lastSeen` | number |
| `partyId` | string optional |

**v1:** self read/write only (not global roster).

### 3.14 Users (`/users/{uid}`)

| Field | Type |
|-------|------|
| `uid` | string (= key) |
| `displayName` | string 1–80 |
| `photoUrl` | string ≤ 2048 optional |
| `updatedAt` | number |

---

## 4. Cloud Function API contracts

All endpoints require Firebase ID token.  
Functions use Admin SDK and **re-check** party authority (Admin bypasses RTDB rules).

### 4.1 `createParty`

**Request**

```json
{
  "partyName": "Friday Night HeartBeatz",
  "passwordProtected": true,
  "pin": "482915"
}
```

- `pin` required iff `passwordProtected === true`; never logged; never returned.
- Server generates `partyId`, writes party (`lifecycle: "active"`, `schemaVersion: 1`), secret **verifier**, discovery, owner `members` + `authenticatedUsers`.

**Response**

```json
{
  "partyId": "-P9xExamplePartyId01",
  "partyName": "Friday Night HeartBeatz",
  "passwordProtected": true,
  "lifecycle": "active",
  "schemaVersion": 1
}
```

**Errors:** `unauthenticated`, `invalid-argument`, `resource-exhausted`.

### 4.2 `joinParty`

**Request**

```json
{
  "partyId": "-P9xExamplePartyId01",
  "pin": "482915"
}
```

- `pin` required when party is password-protected.
- Server: rate-limit attempts; verify verifier; reject if `lifecycle !== "active"`; write member + authenticatedUsers **without** PIN.

**Response**

```json
{
  "partyId": "-P9xExamplePartyId01",
  "role": "member",
  "joinedAt": 1766246520000
}
```

**Errors:** `unauthenticated`, `not-found` (generic where possible), `permission-denied`, `failed-precondition` (closing/closed), `resource-exhausted` (rate limit).

### 4.3 `leaveParty`

**Request:** `{ "partyId": "..." }`  
**Effect:** Remove caller from `members` + `authenticatedUsers`. Owner leave may be rejected or require `closeParty` (product: **owner must close**, not leave — recommend reject owner leave with `failed-precondition`).

### 4.4 `removeMember` (owner)

**Request:** `{ "partyId": "...", "memberUid": "..." }`  
**Effect:** Paired removal; cannot remove owner.

### 4.5 `closeParty` — recoverable saga

**Request:** `{ "partyId": "..." }` (caller must be owner)

**Steps (idempotent):**

1. Authorize owner  
2. Set `lifecycle = "closing"` (block joins/uploads)  
3. Trigger media purge (Worker) while ownership metadata still readable to backend  
4. Delete discovery + `party_secrets`  
5. Delete party tree (or mark `closed` then delete)  
6. Record cleanup failures for retry  

**Response:** `{ "partyId": "...", "lifecycle": "closed" }` or `{ "lifecycle": "closing", "cleanupPending": true }`

Calling twice must not corrupt.

---

## 5. Legacy inventory (from codebase @ `99fdd2b`)

| Legacy shape | Where observed | Target |
|--------------|----------------|--------|
| Member field `userId` | `FirebasePartyHostRepository` member map | `uid` only |
| Client `joinPin` on member write | Join path / rules comments | Removed; Function join |
| Client multi-path create party + plaintext `party_secrets.pin` | `EnhancedFirebasePartyHostRepository` | Function + `pinVerifier` |
| Client writes `authenticatedUsers` | Guest/host flows | Backend only |
| Discovery sometimes carried pin (legacy) | Join comments | Never |
| Party root `ipAddress` / `port` | Party create map | Prefer `venue`; forbid on root in new rules |
| Presence `online` boolean | Older presence APIs | `state` string enum |
| Venue without `mode` | `VenueMeta` (enabled/ip/port/…) | Add `mode`; map enabled LAN → `lan_http` |
| Sync rich SET fields | `PartyPlaybackSync` | Keep; validate in rules |
| `live_lock/session` unspecified | Signaling exists under live_lock | Client write denied |

---

## 6. Migration & compatibility policy

### 6.1 Existing RTDB data

1. **Inventory** staging/production keys under `parties`, `party_secrets`, `party_discovery`.  
2. **Backfill (Admin scripts):**  
   - Add `schemaVersion: 1` and `lifecycle: "active"` where missing on live parties.  
   - Rewrite member `userId` → `uid` if needed.  
   - Strip `joinPin` from any member records.  
   - Move plaintext `parties/{id}/pin` into hashed `party_secrets` then delete party `pin`.  
3. **Orphan cleanup:** parties without owner; secrets without party; discovery without party.  
4. **Do not** leave plaintext PINs readable under `parties`.

### 6.2 App compatibility

| Client generation | Policy |
|-------------------|--------|
| New app (post-migration) | Functions for lifecycle; no secret/member client writes |
| Old app still on store | **Cannot** bypass new rules; party create/join will fail against new rules — force upgrade messaging |
| Rollback of a bad app build | Roll **compatible** app/backend versions; **never** re-open insecure production rules to support old clients |

### 6.3 Staging

All Phase 2–3 cutovers run on a **staging Firebase project** and staging Worker first.

---

## 7. Media key convention

Canonical object key / storage key:

```text
parties/{partyId}/tracks/{trackId}.{ext}
```

- Worker validates prefix matches authorized `partyId`.  
- Android must not invent arbitrary keys outside this pattern for party media.  
- `mediaUrl` may be a short-lived signed URL; authorization is membership + Worker, not possession of URL alone.

---

## 8. Phase 0 exit criteria (checklist)

- [x] Canonical schemas documented  
- [x] `venue.mode` allowlist frozen (`cloud_url`, `lan_http`, `off`)  
- [x] `live_lock/session` decision: backend-only / not client-schema in v1  
- [x] Function API contracts defined  
- [x] Legacy field inventory from current main  
- [x] Migration, compatibility, secret cleanup policy written  
- [x] Staging requirement stated  
- [ ] Human: create staging Firebase project + empty staging data (ops)  
- [ ] Human: confirm production PIN hash algorithm choice at Function implement time  

**Phase 0 contracts are complete for engineering.** Ops still creates staging projects when Phase 2 starts.

---

## 9. Next phase

- **Workstream A:** Phase 1.1–1.2 native DSP mailbox + JNI lifetime  
- **Workstream B:** Phase 2 Cloud Functions against these contracts on staging  

Do **not** deploy production RTDB rules until Phase 2–3 complete on staging.
