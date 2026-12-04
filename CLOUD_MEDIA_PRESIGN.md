# Party media — Cloudflare Workers + R2

## Architecture

Android never holds R2 credentials. Uploads:

1. Host signs in (Firebase Auth).
2. App requests `POST {PRESIGN_API_BASE_URL}/v1/party-media/upload-grant` with the Firebase ID token.
3. Worker verifies the token, confirms **party owner**, returns presigned PUT/GET/DELETE URLs.
4. App PUTs the audio file to `uploadUrl`.
5. Guests play `playableUrl` (member-gated refresh via `/playable-url`).
6. Party end → host calls `/v1/party-media/delete-party`; Worker deletes `parties/{partyId}/` prefix.

## Deploy the Worker

```bash
cd workers/party-media
npm install

# Edit wrangler.toml: R2_ENDPOINT, FIREBASE_DATABASE_HOST, R2_BUCKET

npx wrangler secret put R2_ACCESS_KEY_ID
npx wrangler secret put R2_SECRET_ACCESS_KEY

npx wrangler deploy
```

Create an R2 bucket (`heartbeatz-party-tracks`) and an R2 API token with Object Read & Write on that bucket. Put the S3 endpoint as `R2_ENDPOINT` (`https://<ACCOUNT_ID>.r2.cloudflarestorage.com`).

## Android config

In project-root `local.properties` (gitignored):

```
PRESIGN_API_BASE_URL=https://heartbeatz-party-media.<subdomain>.workers.dev
```

Rebuild the app. `BuildConfig.PRESIGN_API_BASE_URL` is injected into `PartyMediaConfig`.

## Firebase RTDB

Party rules must allow the caller to read `ownerId`, `members/{uid}`, and `authenticatedUsers/{uid}` so the Worker can authorize with the user's ID token via the RTDB REST API.

## Health

`GET {worker}/health` → `{ "ok": true }`
