# Party media — presigned R2 (production)

## Rule

**Never put Cloudflare R2 secret access keys in the Android app.**

| Environment | Mechanism |
|-------------|-----------|
| Debug | Supabase via `PartyMediaConfig.debugDefaults()` |
| Release | `CLOUDFLARE_R2` + `presignApiBaseUrl` (HTTPS API) |

## Client flow

1. User signs in (Firebase Auth).
2. Host uploads a party track → `R2PartyMediaStore` obtains a Firebase ID token.
3. `HttpPresignedMediaAuth` calls `POST {presignApiBaseUrl}/v1/party-media/upload-grant`.
4. Client **PUT**s the audio bytes to the returned `uploadUrl`.
5. Guests play `playableUrl` (CDN or short-lived GET).
6. Party end → `POST .../delete-party` (backend lists+deletes prefix).

## Backend contract (JSON)

```
POST /v1/party-media/upload-grant
Authorization: Bearer <firebase-id-token>
{ "partyId", "trackId", "objectKeyHint", "mimeType", "contentLength" }
→ { "objectKey", "uploadUrl", "playableUrl?", "deleteUrl?", "expiresAtEpochMs?" }

POST /v1/party-media/playable-url  → { "playableUrl" }
POST /v1/party-media/delete-url   → { "deleteUrl?" }
POST /v1/party-media/delete-party → { "deletedCount" }
```

Server must verify:

- Token is a valid Firebase ID token
- Caller is party **owner** (upload/delete) or **member** (playable GET)
- Object keys stay under `parties/{partyId}/…`

## Config

```java
PartyMediaConfig c = PartyMediaConfig.forRuntime(false);
c.presignApiBaseUrl = "https://api.yourdomain.com";
c.r2PublicBaseUrl = "https://media.yourdomain.com"; // optional CDN
```

## Files

| Class | Role |
|-------|------|
| `PresignedMediaAuth` | Interface |
| `HttpPresignedMediaAuth` | HTTP client |
| `R2PartyMediaStore` | PUT/DELETE using grants only |
| `PartyMediaStoreProvider` | Wires R2 + Http auth when configured |
