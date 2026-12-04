# Venue auth & media config (P1)

## Venue LAN authentication

Host generates a 192-bit random **accessToken** when the HTTP server starts.

| Channel | Role |
|---------|------|
| `parties/{id}/venue.accessToken` | Shared with **party members only** (Firebase membership rules) |
| `GET /party/track/{id}?token=` | Media3 playback URL |
| `Authorization: Bearer` | Alternate header form |
| `GET /party/health` | Unauthenticated liveness only |

Track ids containing `..` or `/` are rejected. Requests without a matching token receive **401**.

Tokens are cleared on `stopHost()`. URLs from `lanTrackUrl()` always append the current token when present.

## Media backend selection

```text
BuildConfig.DEBUG == true  → PartyMediaConfig.debugDefaults()  (Supabase testing)
BuildConfig.DEBUG == false → backend CLOUDFLARE_R2, empty Supabase secrets
```

Release builds **must not** embed the debug Supabase publishable key path as the active config.
Fill R2 endpoint / keys (preferably via backend-issued presigned URLs — see `R2PartyMediaStore` TODOs) before production traffic.

`PartyMediaConfig.isConfigured()` gates upload readiness; AppContainer logs a warning when false.
