# HeartBeatz — Production Remediation Plan

**Status:** Phase 0 contracts COMPLETE · Phase 1 DSP COMPLETE · Phase 2 Functions package COMPLETE (deploy pending)  
**Baseline main:** `99fdd2b`  
**Principle:** Security-boundary migration across Android, RTDB, Cloud Functions, and media Worker — not rules-only.

**Preserve:** AppContainer, PartyLiveBridge, SettingRepository, PlayerChromeCoordinator, SoundEngineHolder.

---

## Phase 0 — COMPLETE

Canonical contracts, migration policy, venue modes, live_lock decision, and Function APIs are frozen in:

- [`docs/contracts/PHASE_0_PARTY_CONTRACTS.md`](docs/contracts/PHASE_0_PARTY_CONTRACTS.md)
- [`docs/contracts/PHASE_0_STATUS.md`](docs/contracts/PHASE_0_STATUS.md)

**Do not** deploy production RTDB rules until Phase 2–3 finish on staging.

---

## Workstreams

| Stream | Scope | Order |
|--------|--------|-------|
| **A — Native audio** | Phase 1.1–1.2 | May start immediately |
| **B — Party security** | Phase 0 ✓ → 2 → 3 → 4 | Hard dependencies |
| **C — Quality / CI** | Basic CI from Phase 1; full gate in Phase 6 | Start early |

---

## Remaining phases (summary)

### Phase 1 — Native DSP (P0)
- **1.1** Race-free snapshot publication (triple-buffer or equivalent): no audio-thread mutex/alloc; defined overload behavior; stress + TSan where practical.
- **1.2** Engine lifetime for **all** JNI paths (process, setters, getters, spectrum, reset, concurrent close/recreate); safe lease before use; destroy off audio thread.

### Phase 2 — Backend lifecycle
- **Code:** `functions/` + `PartyCloudFunctions.java` (see `docs/contracts/PHASE_2_STATUS.md`)
- Functions: `createParty`, `joinParty`, `leaveParty`, `removeMember`, `closeParty` per Phase 0 contracts.
- Hashed PIN verifier; rate limits; recoverable **saga** close (not one ACID transaction across RTDB+R2).
- Authz + malformed-payload tests.

### Phase 3 — Android migration + staging rules
- Remove client membership/secret/discovery creates.
- Deploy proposed least-privilege rules to **staging**; full allow/deny emulator matrix; CI fails if emulator required and down.

### Phase 4 — Media Worker
- Release fail-closed without presign/R2; canonical keys; incomplete delete = failure; cleanup resume; URL refresh.

### Phase 5 — Settings / transport / DSP honesty / Settings UI
- Deterministic settings bootstrap; no long main-thread Room wait; FIFO transport; param apply audit; EQ navigation; string resources.

### Phase 6 — CI consolidation
- Enforce full pipeline; no silent-skipped rules tests; device matrix before “production” label.

---

## Rollback policy

Roll compatible app/backend versions. **Never** restore insecure production rules to support old clients.

---

## Evidence required (per phase)

Commit hash, test results, staging config. See Phase 0 status and original engineering review for matrices.

---

## Document history

| Date | Note |
|------|------|
| 2026-12-20 | Initial plan + refinements |
| 2026-12-24 | Phase 0 contracts completed; plan points at docs/contracts |
