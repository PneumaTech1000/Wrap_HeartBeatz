# Domain threading (HeartBeatz)

**Status:** Enforced via `DomainThreads`  
**Related:** `PLAYHEAD_AUTHORITY.md`, `ARCHITECTURE_DI.md`

---

## 1. One rule

| Kind of work | Thread |
|--------------|--------|
| LiveData / UI / Media3 commands (play, pause, seek, prepare) | **Main** |
| SET TimeEngine apply + guest bridge transport | **Main** |
| Firebase RTDB callbacks | Often background → **post to main** before domain apply |
| Upload / purge / HTTP probe / Room heavy scan | **Background IO** |
| Native DSP process audio | Audio callback (owned by Sound_Engine; do not block) |

Never call `PlaybackStateRepository.seekTo` / `play` / `pause` from a random worker without hopping to main.

---

## 2. Party pipeline

```text
Firebase sync listener  (worker)
        │  DomainThreads.runOnMain
        ▼
PartyLiveBridge.onGuestSync     (main)
        │
        ▼
TimeEngine.applySchedule        (main)
        │
        ▼
TimeEnginePlayerBridge          (main) → Media3
```

Host:

```text
Media3 / LiveData (main)
        │
        ▼
HostSetPublisher.publish*       (main)
        │
        ▼
Firebase write                  (async network)
```

Upload:

```text
Main (user plays track)
        │
        ▼
PartyTrackUploader.io           (background)
        │  DomainThreads.runOnMain
        ▼
LiveData status → host handoff  (main)
```

---

## 3. EQ / engine recreate

| Event | Thread | Notes |
|-------|--------|-------|
| User moves EQ knob | Main | `EqDspApplicator` on main |
| Output route change | Main (monitor callback may post) | Re-apply profile on main |
| Player session recreate | Main | Re-bind DSP after Media3 ready on main |

Do not apply EQ from the upload thread or Firebase worker.

---

## 4. API

```java
DomainThreads.runOnMain(() -> { /* LiveData + Media3 */ });
DomainThreads.runOnMainAtFront(...); // urgent transport
DomainThreads.io("party-upload").execute(...);
DomainThreads.assertMain("TimeEnginePlayerBridge.seek");
```

---

## 5. Done criteria

- [x] Shared `DomainThreads` helper  
- [x] Guest sync + bridge transport assert/post main  
- [x] Uploader / venue probe stay on IO, results on main  
- [x] This document matches runtime  
