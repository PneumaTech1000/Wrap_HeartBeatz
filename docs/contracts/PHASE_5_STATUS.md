# Phase 5 — Settings, transport, DSP honesty, polish

**Status:** Implemented in repo

| ID | Item | Result |
|----|------|--------|
| 5.1 | Settings bootstrap order | Prefs seed → Room merge on `settings-io` → **then** Flow observe |
| 5.2 | Theme without long main wait | `HeartBeatzApp` applies theme from prefs; no `awaitReady(1500)` on main |
| 5.3 | Deterministic init | Documented in `SettingRepository`; observe cannot race ahead of merge |
| 5.4 | `runTransport` FIFO | Uses `runOnMain` (not `postAtFrontOfQueue`) |
| 5.5 | DSP param audit | `docs/contracts/DSP_PARAM_AUDIT.md` |
| 5.6 | Direct-buffer `nativeProcess` | Deferred (optional profiling) |
| 5.7 | Settings → Equalizer | `PlayerChromeCoordinator.requestOpenEqualizer()` + Home observe |

## Follow-ups

- Automated regression test for prefs/theme round-trip (Phase 6 CI).
- Optional direct `FloatBuffer` JNI process path after device profiling.
