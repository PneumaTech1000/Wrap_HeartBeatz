# DSP thread safety (Sound_Engine)

**P0 — native lifetime and parameter updates**

## Model

```
UI / EQ thread                    Audio (Media3) thread
      │                                    │
      │  pending params (atomics)          │
      ├──────────────────────────────────►│ applyPending() at block start
      │                                    │ processBlock(...)
      │                                    │
configure/recreate                         │
  unpublish instance ─────────────────────►│ process() sees handle==0 → no-op
  wait processDepth / leases               │
  nativeDestroy                            │
```

## Rules

1. **Never** call DSPark mutators from JNI on the UI thread against live processors.
   Setters write a **pending mailbox**; the audio thread applies them in `applyPending()`.
2. **Enable flags** use `std::atomic<bool>` read during `process()`.
3. **Destroy order:** clear Java `nativeHandle` → wait for process depth/leases → `delete Engine`.
4. **Holder order:** set `instance = null` before `close()` so `getCurrent()` cannot return a dying engine.
5. **`process()` after release** is a no-op (does not throw) so Media3 cannot crash on swap.

## Files

| File | Role |
|------|------|
| `native-lib.cpp` | `PendingParams`, process leases, safe destroy |
| `SoundEngine.java` | Java process depth + close wait |
| `SoundEngineHolder.java` | Unpublish-before-destroy, generation |
| `DspAudioProcessor.java` | Format → configure; process no-op if retired |

## Not solved here

- Direct `ByteBuffer` JNI path (allocation/copy reduction) — P3.
- Full lock-free multi-producer command queue — mailbox is sufficient for UI-rate updates.
