# DSP thread safety (Sound_Engine)

## Parameter transport

UI/JNI writers update a **double-buffered** `ParamSnapshot` under a **write mutex**
(`ParamMailbox`). The audio thread only **loads the published index** and reads
that slot. Writers never mutate the slot the audio thread is reading.

## Engine lifetime

Every JNI entry that touches `Engine` uses `acquireEngine` / `releaseEngine`
(process leases). `nativeDestroy` sets `alive = false`, waits for leases to
reach zero, and **leaks the engine rather than use-after-free** if leases remain.

## SoundEngineHolder

`getCurrent()` is an `AtomicReference` load (non-blocking). It **never creates**
an engine. `configure()` runs on the control plane only and unpublishes the
previous engine before `close()`.
