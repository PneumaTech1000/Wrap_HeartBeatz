# Playhead authority (single pipeline)

**Status:** Enforced in code via `PartyPlayheadAuthority` + `TimeEnginePlayerBridge`  
**Related:** `SERVER_EPOCH_TIMELINE.md`, `TIME_ENGINE_ARCHITECTURE.md`, `CLOUD_MEDIA.md`

---

## 1. One question

> **Who is allowed to decide “where is the song right now?” for a given role?**

There must be **exactly one** answer per role. Alternate transports (Venue LAN URL, Live Lock WebRTC) are **not** second brains.

---

## 2. Authority by role

| Role | Playhead authority | Local Media3 role |
|------|--------------------|-------------------|
| **Solo** (no party) | User + `PlaybackStateRepository` / Media3 | Primary player |
| **Host** (Standard Party) | Host’s Media3 position is **local only**. Remote truth is **SET** packets the host **publishes** to `parties/{id}/sync` | Plays cloud/local URL for the host device |
| **Guest** (Standard Party) | **TimeEngine** ideal from SET (`epochMediaMs` + server clock). **Only** `TimeEnginePlayerBridge` may seek/play/pause for sync | Renders the ideal timeline |
| **Guest** (Live Lock active) | **WebRTC audio stream** (timeline = stream). SET does **not** drive Media3 | SET Media3 muted / not chase-seeking |
| **Venue LAN** | **Not** a playhead authority. Only resolves a faster `mediaUrl` (same track, same SET timeline) | Same SET pipeline, different URL |

---

## 3. Standard Party pipeline (the product default)

```text
HOST
  Media3 position (local)
       │
       ▼
  PartyLiveBridge.publishFullSync()
       │  epochMediaMs, epochServerMs, scheduleId, isPlaying, mediaUrl…
       ▼
  Firebase parties/{id}/sync
       │
       ▼
GUEST PartyLiveBridge.onGuestSync()
       │  sticky URL, optional Venue URL resolve (transport only)
       ▼
  TimeAnchor.fromSync()
       │
       ▼
  TimeEngine.applySchedule()     ← ideal position authority
       │
       ▼
  TimeEnginePlayerBridge         ← sole Media3 commander for guest sync
       │
       ▼
  PlaybackStateRepository → Media3
```

**Forbidden on guest (Standard mode):**

- Seeking/playing from raw `positionMs` heartbeats without TimeEngine  
- Parallel “soft seek” loops outside `TimeEnginePlayerBridge`  
- Venue code calling `seekTo` / `play`  
- Live Lock and SET both commanding Media3 at once  

---

## 4. Live Lock (optional overlay)

```text
HOST mic/mix → WebRTC → GUEST remote AudioTrack
```

When `LiveLockManager.isLiveNow()`:

1. `PartyPlayheadAuthority` mode = `LIVE_LOCK`  
2. Guest **suppresses** SET → Media3 chase (`TimeEnginePlayerBridge` no-ops transport)  
3. SET packets may still update **UI metadata** only  

Leaving Live Lock restores `STANDARD_SET` without creating a second engine.

---

## 5. Venue LAN (optional transport)

```text
SET mediaUrl (cloud)  ──┐
                        ├── VenueMediaUrlResolver → preferred URL
SET lanMediaUrl (LAN) ──┘
         │
         ▼
   same TimeEngine / same scheduleId
```

Venue **never** owns epoch or scheduleId.

---

## 6. Code map

| Type | Duty |
|------|------|
| `PartyPlayheadAuthority` | Mode + gate: may guest Media3 be sync-driven? |
| `PartyLiveBridge` | Host publish; guest ingest; mode switches |
| `TimeEngine` | Ideal position math only |
| `TimeEnginePlayerBridge` | Sole guest Media3 sync executor |
| `VenueCoordinator` / `VenueMediaUrlResolver` | URL preference only |
| `LiveLockManager` | WebRTC session; signals audio-authoritative |

---

## 7. Done criteria

- [x] Document matches runtime gate  
- [x] Guest Media3 sync commands go through `TimeEnginePlayerBridge` + authority gate  
- [x] Live Lock sets mode so SET does not seek  
- [x] Venue does not seek/play  

---

## 8. What not to add

- A second “sync service” that also calls `seekTo`  
- Host writing ideal for guests without epoch fields  
- Guest using device wall clock as truth without `PartyServerClock` offset  
