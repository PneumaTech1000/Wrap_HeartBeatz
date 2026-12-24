# Phase 4 — Media Worker + cleanup

**Status:** Hardening implemented in repo — deploy Worker + set `PRESIGN_API_BASE_URL` required

## Worker (`workers/party-media`)

| Control | Behavior |
|---------|----------|
| R2 env missing | `503 r2_not_configured` on media routes (health still reports `r2Configured`) |
| MIME allowlist | `audio/mpeg`, `mp4`, `aac`, `ogg`, `wav`, `flac` only |
| Max upload grant | 100 MiB declared `contentLength` |
| Object keys | Forced under `parties/{partyId}/…` |
| `delete-party` | Owner-only; incomplete list/delete → `502 party_delete_incomplete` (retryable) |
| Auth | Firebase ID token on all POST routes |

## Android

| Control | Behavior |
|---------|----------|
| Release + missing presign URL | `IllegalStateException` — **no silent NoOp** |
| Debug + missing URL | NoOp allowed with warning |
| Explicit `Backend.NOOP` | Debug only |

## Ops checklist

1. `cd workers/party-media && npx wrangler deploy` with R2 secrets set.
2. Set `PRESIGN_API_BASE_URL` in `local.properties` / CI to Worker origin (`https://…`).
3. Optional: set Functions `PARTY_MEDIA_PURGE_URL` to `{origin}/v1/party-media/delete-party`.
4. Test: upload grant → PUT → playable URL → delete-party → confirm zero objects under prefix.
5. Interrupt delete mid-prefix; retry until `complete: true`.

## Out of scope (later)

- Automatic cleanup worker polling `party_cleanup_queue` (Functions leave queue entries when purge fails).
