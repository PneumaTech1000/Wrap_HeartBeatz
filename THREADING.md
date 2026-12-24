# Domain threading (HeartBeatz)

**Status:** Policy + main-thread transport boundary (not a full static checker)

**Related:** `PLAYHEAD_AUTHORITY.md`, `ARCHITECTURE_DI.md`, `DomainThreads.java`

## Intended threads

| Work | Thread |
|------|--------|
| LiveData / UI | Main |
| Media3 transport (`play`/`pause`/`seek`/party stream) | Main via `DomainThreads.runTransport` |
| TimeEngine schedule apply | Main |
| Firebase callbacks → domain | Post to main before mutating domain |
| Upload / file / scan | Background IO (`sharedIo` / dedicated executors) |
| Native DSP process | Audio callback thread |

## Enforcement

- `DomainThreads.assertMain(where)` — **logs** on violation (diagnostic).
- `DomainThreads.runTransport(r)` — **marshals** Media3 commands to main (front-of-queue).
- `PlaybackStateManager` play/pause/seek/next/previous/party stream use `runTransport`.

IO and DSP must **not** be moved to main.

## Debug tip

Filter logcat for `DomainThreads` and `PlaybackStateManager` when diagnosing thread issues.


## Media3 transport (`DomainThreads.runTransport`)

Normal transport commands (play, pause, seek, queue mutations) run on the main
looper in **FIFO** order via `runOnMain`. Do not use `runOnMainAtFront` for ordinary
commands — that starves earlier work and reorders state updates.
