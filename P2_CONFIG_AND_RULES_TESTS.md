# P2 follow-up: configChanges + rules tests

## Activity configuration changes

`MainActivity` now declares **only** `android:configChanges="uiMode"`.

| Change | Behavior |
|--------|----------|
| Night / day theme | Handled in-process (`onConfigurationChanged`) — avoids player chrome jumps |
| Orientation, size, keyboard | **Activity recreates** — ViewModels / playback retain state |

## Firebase rules tests

Location: `tools/firebase-rules-tests/`

Covers (when emulator is running):

- Unauthenticated party read denied
- Non-member private party read denied
- Create with matching `ownerId` allowed
- Forged `ownerId` denied
- `party_discovery` readable when authenticated
- Non-member WebRTC signaling write denied

## CI sample

`docs/ci/android-ci.yml.sample` — copy to `.github/workflows/` with a token that has **workflow** scope.
