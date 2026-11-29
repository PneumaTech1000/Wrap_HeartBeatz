package com.giga.tech1000.heartbeatz.architecture.timeengine;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic proof of Server Epoch Timeline math (no device, no Firebase).
 */
public class SetTimelineMathTest {

    private static final long HARD = TimeEngine.HARD_DRIFT_MS; // 1200
    private static final long MIN_SEEK = TimeEngine.MIN_SEEK_INTERVAL_MS; // 5000
    private static final long DUR = 180_000L;

    // ── idealFromEpoch ────────────────────────────────────────────────────

    @Test
    public void ideal_paused_staysAtEpochMedia() {
        long ideal = SetTimelineMath.idealFromEpoch(
                12_000L, 1_000_000L, 1_000_500L, false, DUR);
        assertEquals(12_000L, ideal);
    }

    @Test
    public void ideal_playing_advancesWithServerElapsed() {
        // epoch at media 10s when server=1_000_000; 3s later → 13s
        long ideal = SetTimelineMath.idealFromEpoch(
                10_000L, 1_000_000L, 1_003_000L, true, DUR);
        assertEquals(13_000L, ideal);
    }

    @Test
    public void ideal_playing_doesNotGoNegativeOnClockSkew() {
        // serverNow before epochServer → elapsed 0
        long ideal = SetTimelineMath.idealFromEpoch(
                5_000L, 2_000_000L, 1_999_000L, true, DUR);
        assertEquals(5_000L, ideal);
    }

    @Test
    public void ideal_clampsToDuration() {
        long ideal = SetTimelineMath.idealFromEpoch(
                170_000L, 1_000_000L, 1_050_000L, true, DUR);
        assertEquals(DUR, ideal);
    }

    @Test
    public void ideal_incompleteEpoch_returnsMinusOne() {
        assertEquals(-1L, SetTimelineMath.idealFromEpoch(-1, 1, 2, true, DUR));
        assertEquals(-1L, SetTimelineMath.idealFromEpoch(0, -1, 2, true, DUR));
    }

    @Test
    public void idealLegacy_playing_addsSinceReceive() {
        assertEquals(8_000L, SetTimelineMath.idealLegacy(5_000L, true, 3_000L, DUR));
    }

    @Test
    public void idealLegacy_paused_ignoresSinceReceive() {
        assertEquals(5_000L, SetTimelineMath.idealLegacy(5_000L, false, 3_000L, DUR));
    }

    // ── scheduleId ────────────────────────────────────────────────────────

    @Test
    public void staleScheduleId_rejectsOlder() {
        assertTrue(SetTimelineMath.isStaleScheduleId(10, 20));
        assertFalse(SetTimelineMath.isStaleScheduleId(20, 10));
        assertFalse(SetTimelineMath.isStaleScheduleId(20, 20));
        assertFalse(SetTimelineMath.isStaleScheduleId(0, 20));
    }

    // ── decideLockedCorrection ────────────────────────────────────────────

    @Test
    public void correction_aligned_isNone() {
        SetTimelineMath.CorrectionDecision d = SetTimelineMath.decideLockedCorrection(
                50_000L, 50_100L, true, true, false, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.NONE, d.kind);
    }

    @Test
    public void correction_softDriftUnderHard_isNone() {
        // 800ms off — under HARD_DRIFT 1200
        SetTimelineMath.CorrectionDecision d = SetTimelineMath.decideLockedCorrection(
                50_000L, 50_800L, true, true, false, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.NONE, d.kind);
    }

    @Test
    public void correction_hardDrift_seeksWhenWindowOpen() {
        SetTimelineMath.CorrectionDecision d = SetTimelineMath.decideLockedCorrection(
                50_000L, 52_000L, true, true, false, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.HARD_SEEK, d.kind);
        assertEquals(52_000L, d.idealPositionMs);
        assertEquals(-2_000L, d.driftMs);
    }

    @Test
    public void correction_hardDrift_throttledWhenSeekRecent() {
        long now = 20_000L;
        long lastSeek = now - 1_000L; // only 1s ago; MIN is 5s
        SetTimelineMath.CorrectionDecision d = SetTimelineMath.decideLockedCorrection(
                50_000L, 52_000L, true, true, false, HARD, MIN_SEEK, now, lastSeek);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.NONE, d.kind);
    }

    @Test
    public void correction_transportMismatch_wins() {
        SetTimelineMath.CorrectionDecision d = SetTimelineMath.decideLockedCorrection(
                50_000L, 50_000L, true, false, false, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.TRANSPORT, d.kind);
        assertTrue(d.wantPlaying);
    }

    @Test
    public void correction_scheduleStale_returnsStale() {
        SetTimelineMath.CorrectionDecision d = SetTimelineMath.decideLockedCorrection(
                50_000L, 50_000L, true, true, true, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.STALE, d.kind);
    }

    @Test
    public void correction_paused_onlyHardNudge() {
        // 500ms off while paused — no seek
        SetTimelineMath.CorrectionDecision soft = SetTimelineMath.decideLockedCorrection(
                10_000L, 10_500L, false, false, false, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.NONE, soft.kind);

        // 2s off while paused — hard seek
        SetTimelineMath.CorrectionDecision hard = SetTimelineMath.decideLockedCorrection(
                10_000L, 12_000L, false, false, false, HARD, MIN_SEEK, 10_000L, 0L);
        assertEquals(SetTimelineMath.CorrectionDecision.Kind.HARD_SEEK, hard.kind);
    }

    @Test
    public void seekWindow_openWhenNeverSeeked() {
        assertTrue(SetTimelineMath.seekWindowOpen(1000L, 0L, MIN_SEEK));
    }

    @Test
    public void clamp_bounds() {
        assertEquals(0L, SetTimelineMath.clamp(-5, DUR));
        assertEquals(DUR, SetTimelineMath.clamp(DUR + 10, DUR));
        assertEquals(42L, SetTimelineMath.clamp(42, DUR));
    }
}
