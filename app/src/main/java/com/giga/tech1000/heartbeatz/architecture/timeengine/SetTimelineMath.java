package com.giga.tech1000.heartbeatz.architecture.timeengine;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Pure Server Epoch Timeline math — no Android clock, no Firebase, no LiveData.
 * Used by {@link TimeEngine} at runtime and by unit tests for deterministic proof.
 *
 * @see PLAYHEAD_AUTHORITY.md
 * @see SERVER_EPOCH_TIMELINE.md
 */
public final class SetTimelineMath {

    private SetTimelineMath() {}

    /**
     * Ideal media position (ms into track) from SET epoch fields.
     *
     * <pre>
     * if (!playing) ideal = epochMediaMs
     * else          ideal = epochMediaMs + max(0, serverNowMs - epochServerMs)
     * ideal = clamp(ideal, 0, durationMs) when duration known
     * </pre>
     *
     * @return ideal ms, or -1 if epoch incomplete
     */
    public static long idealFromEpoch(
            long epochMediaMs,
            long epochServerMs,
            long serverNowMs,
            boolean isPlaying,
            long durationMs) {
        if (epochMediaMs < 0 || epochServerMs < 0) return -1L;
        if (!isPlaying) {
            return clamp(epochMediaMs, durationMs);
        }
        long elapsed = Math.max(0L, serverNowMs - epochServerMs);
        return clamp(epochMediaMs + elapsed, durationMs);
    }

    /**
     * Legacy ideal when epoch is absent: position + time since receive while playing.
     */
    public static long idealLegacy(
            long positionMs,
            boolean isPlaying,
            long sinceReceiveMs,
            long durationMs) {
        if (!isPlaying) {
            return clamp(positionMs, durationMs);
        }
        return clamp(positionMs + Math.max(0L, sinceReceiveMs), durationMs);
    }

    /**
     * Correction decision for locked free-run (no pitch-bend in current policy).
     *
     * @param hardDriftMs  absolute drift above this → hard seek (if seek window open)
     * @param minSeekIntervalMs  throttle between hard seeks
     * @param nowMonoMs    monotonic clock sample
     * @param lastSeekMonoMs last hard-seek mono time (0 if never)
     * @param scheduleStale true if anchor too old
     */
    @NonNull
    public static CorrectionDecision decideLockedCorrection(
            long localPositionMs,
            long idealMs,
            boolean hostPlaying,
            boolean localPlaying,
            boolean scheduleStale,
            long hardDriftMs,
            long minSeekIntervalMs,
            long nowMonoMs,
            long lastSeekMonoMs) {

        if (scheduleStale) {
            return CorrectionDecision.stale(idealMs);
        }
        if (idealMs < 0) {
            return CorrectionDecision.none();
        }

        long drift = localPositionMs - idealMs;
        long abs = Math.abs(drift);

        if (hostPlaying != localPlaying) {
            return CorrectionDecision.transport(hostPlaying, idealMs, drift);
        }

        if (!hostPlaying) {
            if (abs > hardDriftMs && seekWindowOpen(nowMonoMs, lastSeekMonoMs, minSeekIntervalMs)) {
                return CorrectionDecision.hardSeek(idealMs, drift);
            }
            return CorrectionDecision.none();
        }

        // Playing: free-run under hard threshold
        if (abs < hardDriftMs) {
            return CorrectionDecision.none();
        }
        if (seekWindowOpen(nowMonoMs, lastSeekMonoMs, minSeekIntervalMs)) {
            return CorrectionDecision.hardSeek(idealMs, drift);
        }
        return CorrectionDecision.none();
    }

    public static boolean seekWindowOpen(long nowMonoMs, long lastSeekMonoMs, long minSeekIntervalMs) {
        if (lastSeekMonoMs <= 0L) return true;
        return (nowMonoMs - lastSeekMonoMs) >= minSeekIntervalMs;
    }

    public static long clamp(long pos, long durationMs) {
        if (pos < 0) return 0L;
        if (durationMs > 0 && pos > durationMs) return durationMs;
        return pos;
    }

    /** Whether a new scheduleId must replace a previously applied one. */
    public static boolean isStaleScheduleId(long incomingScheduleId, long highestApplied) {
        return incomingScheduleId > 0 && highestApplied > 0 && incomingScheduleId < highestApplied;
    }

    /**
     * Immutable correction result (mirrors {@link TimeEngine.Correction} kinds for pure tests).
     */
    public static final class CorrectionDecision {
        public enum Kind {
            NONE,
            TRANSPORT,
            HARD_SEEK,
            STALE
        }

        public final Kind kind;
        public final long idealPositionMs;
        public final long driftMs;
        public final boolean wantPlaying;

        private CorrectionDecision(Kind kind, long ideal, long drift, boolean wantPlaying) {
            this.kind = kind;
            this.idealPositionMs = ideal;
            this.driftMs = drift;
            this.wantPlaying = wantPlaying;
        }

        @NonNull
        public static CorrectionDecision none() {
            return new CorrectionDecision(Kind.NONE, -1L, 0L, false);
        }

        @NonNull
        public static CorrectionDecision transport(boolean wantPlaying, long ideal, long drift) {
            return new CorrectionDecision(Kind.TRANSPORT, ideal, drift, wantPlaying);
        }

        @NonNull
        public static CorrectionDecision hardSeek(long ideal, long drift) {
            return new CorrectionDecision(Kind.HARD_SEEK, ideal, drift, true);
        }

        @NonNull
        public static CorrectionDecision stale(long ideal) {
            return new CorrectionDecision(Kind.STALE, ideal, 0L, false);
        }
    }
}
