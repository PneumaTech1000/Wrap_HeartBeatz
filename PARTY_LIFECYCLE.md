# Party lifecycle (P1)

## Ownership

| Object | Owner | Destroyed by |
|--------|--------|----------------|
| `FirebasePartySession` / `EnhancedFirebasePartyHostRepository` | `AppContainer` | App process / explicit app shutdown |
| `PartyOrchestrator` | `PartyViewModel` | `onCleared()` → `dispose()` |
| `PartyLiveBridge` | `AppContainer` | `stopAll()` on leave; not destroyed with ViewModel |
| `PartyPlaybackSyncRepository` | `AppContainer` | Listener stop + cache clear on `stopObserving` |

## Session generation

`PartyOrchestrator.sessionGeneration` increments on create, join, leave, and dispose.
Delayed guest-bridge retries capture the generation at schedule time and **no-op** if it no longer matches.

## Sync cache

`PartyPlaybackSyncRepository.observeParty(id)`:

1. Stops previous listener
2. Sets `activePartyId`
3. Posts `null` to LiveData
4. Ignores Firebase callbacks for other party ids

`getSyncForParty(id)` returns a value only when it matches the active party.

## Dispose checklist

`PartyOrchestrator.dispose()`:

- [x] bump session generation
- [x] cancel pending guest-start Runnable
- [x] remove all `observeForever` observers
- [x] stop discovery
- [x] stop LiveBridge / Live Lock
- [x] does **not** call `partyHost.release()`
