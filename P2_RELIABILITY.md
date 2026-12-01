# P2 reliability notes

## TimeEngine schedule transition

`highestScheduleId` is updated **after** computing `isNewScheduleId` from the previous high-water mark.
`trackOrSeek` is true for:

- first anchor
- media URL change
- **new** schedule id
- large in-schedule position jump (> 2s)

Repeated heartbeats with the same schedule id no longer look like “new schedules”.

## Main-thread transport

`PlaybackStateManager` marshals Media3-facing commands through `DomainThreads.runTransport`.

## Cold-start invites

`MainActivity.onCreate` calls `handleIntent(getIntent())` after drawer setup.
Nav selection is retried after 400ms if the panel was not ready.
`onNewIntent` remains the warm-start path.

## CI

`.github/workflows/android-ci.yml` runs unit tests and `assembleDebug` on JDK 21.
