# Phase 1 (Workstream A) — Status

| Item | Status |
|------|--------|
| 1.1 Triple-buffer / race-free snapshot publication | **Done** in `native-lib.cpp` (`ParamMailbox`) |
| 1.2 Engine lifetime all JNI paths | **Done** native leaseState + Java `enter`/`leave`/`close` |
| Stress / TSan tests | **Pending** (recommended on device / host CI) |
| DSP param apply audit (P2) | Not Phase 1 |

**Exit for code path:** complete. Runtime race detection remains a follow-up evidence item.
