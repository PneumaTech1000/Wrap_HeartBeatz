# HeartBeatz

Modern Android music player focused on **local libraries**, **high-quality DSP**, and **Party Mode** synchronized listening.

## Features

| Area | Description |
|------|-------------|
| **Library** | Songs, albums, artists, genres, folders, playlists |
| **Playback** | Media3 / ExoPlayer via `MediaPlayerService` + `PlaybackManager` |
| **DSP / EQ** | Native parametric engine (`Sound_Engine` / DSPark) in the Media3 audio pipeline |
| **Visualizer** | Real-time spectrum visualization |
| **Party Mode** | Host/guest sessions over Firebase + WebRTC |
| **Auth** | Firebase Auth (email/password, Google via Credential Manager) |

## Architecture (high level)

```
UI (Fragments / Panels / ViewModels)
        │
        ▼
UIThread + shared PlaybackStateRepository
        │
        ▼
MediaPlayerThread → CorePlayer → MediaController
        │
        ▼
MediaPlayerService (Media3 MediaLibraryService)
        │
        ├── PlaybackManager (ExoPlayer)
        └── DspAudioProcessor → SoundEngine (native)
```

- **Single playback authority:** Media3 service path
- **Single playback state for UI:** `UIThread.getPlaybackStateRepository()`
- **All EQ / effects:** native `SoundEngine` only (no Android `audiofx`)


## Build requirements

| Item | Version |
|------|---------|
| JDK | **21** |
| Android `compileSdk` | **36** |
| Android `targetSdk` | **37** |
| Android `minSdk` | **26** |
| Node (Functions / Worker) | **20** |

```bash
./gradlew :app:assembleDebug
cd functions && npm install && npm run build
cd workers/party-media && npm install && npm run typecheck
```

CI runs on every push/PR to `main` (Android tests, Sound_Engine assemble, Functions + Worker typecheck, Firebase rules emulator smoke). Rules checks **fail** if the emulator cannot start — they are not silently skipped.

## Modules

| Module | Role |
|--------|------|
| `app` | UI, ViewModels, auth, party host repositories |
| `lib/Media_Player` | Playback service, scanners, `AudioEngine`, DSP processor |
| `lib/Sound_Engine` | Native DSP (`com.giga.tech1000.soundengine`) |
| `lib/Party_Mode` | WebRTC / party session logic |
| `lib/Visualizer_Android` | Visualizer views |
| `lib/Utils`, `Extensions`, `Icons_Pack` | Shared utilities and assets |
| `lib/multiSlidingUpPanel`, `readableBottomBar` | UI components |

## Requirements

- **JDK 21**
- **Android Studio** (recent stable AGP)
- **compileSdk / targetSdk 37**
- **NDK** (for `Sound_Engine`; version pinned in that module’s `build.gradle`)

## Build & run

```bash
./gradlew clean assembleDebug
# Device connected with USB debugging:
./gradlew installDebug
```

Or open the project root in Android Studio and use **Run**.

## Configuration notes

- Firebase: `google-services.json` must be present for Auth / Realtime Database / Party Mode.
- Google Sign-In: set `default_web_client_id` in resources to your OAuth web client id.
- Party Mode needs a network; guests must be signed in.

## Documentation

| File | Purpose |
|------|---------|
| **PROJECT_AUDIT.md** | Living issue list and resolution log (primary engineering tracker) |
| **PROJECT_ROADMAP.md** | Longer-term product / phase plan |
| **PROJECT_OVERVIEW.md** | Product and technical overview |

Older one-off notes were removed in favor of the files above.

## License

Proprietary — PneumaTech / project owners. All rights reserved unless otherwise stated.
