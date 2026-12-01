# Dependency composition (AppContainer)

## Rule

**Do not** call `UIThread.getInstance()` or invent new static service holders.

Obtain dependencies from the application composition root:

```java
AppContainer c = HeartBeatzApp.container(context);
c.partySession();
c.uiThreadOrNull();          // null until MainActivity attaches
c.requireUiThread();         // after MainActivity init
c.playbackRepositoryOrNull();
```

## Lifecycle

1. `HeartBeatzApp.onCreate` → creates `AppContainer` + `FirebasePartySession`
2. `MainActivity` → `new UIThread` → `uiThread.init()` → `container.attachUiThread(uiThread)`
3. `MainActivity.onDestroy` → `container.detachUiThread()`

## Party

- `PartySession` — UI/ViewModel API
- `FirebasePartySession` — default implementation
- `PartyPresenceStore` — `/presence` only
- `EnhancedFirebasePartyHostRepository` — membership/discovery (to be split further later)

## Library catalog

- `AppContainer` creates `SongRepository` and calls `SongRepository.install(...)` at construction.
- App code: `HeartBeatzApp.container(ctx).libraryCatalog()`.
- `media_player` may still call `SongRepository.getInstance()` — that is the **same** installed instance, not a second singleton.
- Fallback construction only if install was skipped (tests).

## Remaining debt

- ViewHolders still reach UIThread via container (prefer PlaybackStateRepository LiveData later)
- Prefer injecting `LibraryCatalog` into long-lived media_player types (PlaybackManager) in a later pass


## Party firebase collaborators (backend weak-spot #1)

`EnhancedFirebasePartyHostRepository` is a **façade** implementing `PartyHostRepository`.
Work is split under `architecture.party.firebase`:

| Type | Responsibility |
|------|----------------|
| `PartyNetworkMonitor` | ConnectivityManager callbacks + LiveData |
| `PartyDiscoveryController` | `/parties` child listener + discovered list |
| `PartyMemberRoster` | `/members` listener + display-name roster |
| `PartyLocalNetworkInfo` | Local IP + secret port helpers |
| `PartyFirebaseSessionModel` | RTDB session DTO for members |
| `PartyPresenceStore` | `/presence` writes (existing) |

Hosting, join/leave, kick, transfer-host, and party document ValueEventListener stay on the façade until a further host-session extract.


## God-class policy (backend weak-spot #6)

Prefer extraction over growing existing types:

| Extracted | From | Responsibility |
|-----------|------|----------------|
| `HostSetPublisher` | `PartyLiveBridge` | Host SET heartbeat / epoch / schedule publish |
| `GuestSyncMetrics` | `PartyLiveBridge` | Guest ideal + quality hysteresis |
| `EqDspApplicator` | `EqualizerViewModel` | AudioEngine push for EQ + effects |

Rule of thumb: new party/EQ rules land in a collaborator, not another 200 lines on the façade.


## Thin ViewModels (weak-spot #8)

- **`PartyOrchestrator`** owns party state machine, discovery, host/guest transitions, LiveBridge + Live Lock.
- **`PartyViewModel`** exposes LiveData + thin command delegates (play/pause still via `PlaybackStateRepository`).
- **EQ:** DSP push lives in `EqDspApplicator`; further preset I/O can move to an `EqSessionStore` later without growing the ViewModel.
