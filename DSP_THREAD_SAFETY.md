# DSP thread safety (Phase 1.1 / 1.2)

## Parameter publication (ParamMailbox)

- **Triple buffer** (3 slots): writers (JNI, mutex-serialized) copy the published slot into a free slot that is neither published nor pinned by the audio thread, mutate it, then publish the new index with `release` ordering.
- **Audio thread** calls `pinAndLoad()` / `unpin()` around `process()` — no mutex, no allocation on the audio path.
- Writers never mutate the pinned or published snapshot under the reader.
- If control updates arrive faster than audio consumes them, intermediate generations may be skipped; the latest published snapshot remains visible.

## Engine lifetime

- Native `leaseState`: bit 31 = shutdown, low bits = outstanding leases.
- `tryAcquireLease` fails once shutdown is set; `nativeDestroy` sets shutdown, waits for zero leases (off audio thread), then deletes — or leaks if leases never drain (prefer leak over UAF).
- Java `SoundEngine`: `closed` + `opDepth` on **all** JNI entry points (process, setters, spectrum). `close()` sets closed, waits for `opDepth == 0`, clears handle, then `nativeDestroy`.

## Tests (recommended)

- Concurrent process + parameter storms + close/recreate.
- Host-native ThreadSanitizer build where practical.
