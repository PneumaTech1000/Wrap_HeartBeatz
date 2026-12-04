package com.giga.tech1000.heartbeatz.architecture.timeengine;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.repositories.PlaybackStateRepository;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;
import com.giga.tech1000.heartbeatz.architecture.party.PartyFailureCode;
import com.giga.tech1000.heartbeatz.architecture.party.PartyFailureReporter;
import com.giga.tech1000.heartbeatz.architecture.party.playhead.GuestPlayheadExecutor;
import com.giga.tech1000.heartbeatz.architecture.party.playhead.PartyPlayheadAuthority;

/**
 * Guest player bridge: BUFFER → ARMED (muted) → LOCKED (audible).
 * <p>
 * <b>Sole Media3 commander for Standard Party guests</b> ({@code PLAYHEAD_AUTHORITY.md}).
 * Transport goes through guarded helpers that consult {@link PartyPlayheadAuthority}.
 * <p>
 * Join mid-track: seek to ideal, wait until near ideal, then release.
 * Lag after lock → STALE (silent) → re-arm once, not every packet.
 */
public final class TimeEnginePlayerBridge implements GuestPlayheadExecutor {
    private static final long ARM_POLL_MS = 80L;
    /** Sparse correction — fewer seeks = less distortion / heat. */
    private static final long CORRECT_INTERVAL_MS = 1_500L;
    private static final long BUFFER_SETTLE_MS = 600L;
    /** After seek, ignore drift checks briefly (Media3 seek is async). */
    private static final long SEEK_SETTLE_MS = 500L;
    /** Accept coarse park at unlock; free-run handles the rest. */
    private static final long RELEASE_TOLERANCE_MS = 1_500L;
    /** Min gap between seeks while arming. */
    private static final long ARM_SEEK_COOLDOWN_MS = 1_200L;
    /** Max time waiting in ARMED before force-release attempt. */
    private static final long ARM_TIMEOUT_MS = 6_000L;
    /** Cap frozen wait so host heartbeats cannot push release forever. */
    private static final long MAX_FROZEN_WAIT_MS = 5_000L;
    /** After RELEASE, no seek/rate (decoder settle, clean audio). */
    private static final long LOCKED_GRACE_MS = 3_000L;
    /** SET validation: ideal vs local every 2s while LOCKED (filter PartyFlow / SET). */
    private static final long DRIFT_LOG_INTERVAL_MS = 2_000L;
    /** Samples of (local−ideal) before applying bias. */
    private static final int BIAS_SAMPLE_TARGET = 6;
    /** Only learn bias if |mean delta| is in this band (ms). */
    private static final long BIAS_MIN_ABS_MS = 200L;
    private static final long BIAS_MAX_ABS_MS = 1_800L;
    /** Max change per learning step. */
    private static final long BIAS_STEP_CAP_MS = 400L;

    private final TimeEngine engine;

    @Nullable private PlaybackStateRepository playback;
    @Nullable private String lastMediaUrl;
    private long lastScheduleId = -1L;
    private boolean releasePosted;
    private boolean metaReadyNotified;
    private boolean loopsActive;

    private long lastArmSeekMonoMs;
    private long armedSinceMonoMs;
    private long lastStaleMonoMs;
    private long lockedSinceMonoMs;

    /** Running sum for auto bias (LOCKED free-run). */
    private long biasSumDelta;
    private int biasSampleCount;
    private long lastBiasApplyMonoMs;
    /**
     * One-shot release deadline in {@link SystemClock#elapsedRealtime()}.
     * Host heartbeats refresh targetServerTime (~lookahead into the future every
     * 2s), which would keep {@link TimeEngine#msUntilRelease()} positive forever.
     * We freeze the first deadline when entering ARMED.
     */
    private long frozenReleaseMonoMs = -1L;
    /** Last playback rate applied — skip redundant setPlaybackSpeed calls. */
    private float lastAppliedRate = 1.0f;

    private final MutableLiveData<Boolean> readyForUi = new MutableLiveData<>(false);

    private final Runnable armLoop = new Runnable() {
        @Override
        public void run() {
            if (!loopsActive || playback == null) return;
            TimeEnginePhase phase = engine.phase();
            if (phase != TimeEnginePhase.ARMED && phase != TimeEnginePhase.BUFFERING) {
                return;
            }
            TimeAnchor latest = engine.latestAnchor();
            // Host paused: stay buffered & silent — never force-release into play
            if (latest != null && !latest.isPlaying) {
                forceSilent();
                DomainThreads.postOnMainDelayed(this, 500L);
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long untilFrozen = frozenReleaseMonoMs > 0
                    ? frozenReleaseMonoMs - now
                    : engine.msUntilRelease();
            if (untilFrozen > 50) {
                long delay = Math.min(Math.max(untilFrozen / 2, ARM_POLL_MS), 250L);
                DomainThreads.postOnMainDelayed(this, delay);
                return;
            }
            tryRelease();
        }
    };

    private final Runnable correctLoop = new Runnable() {
        @Override
        public void run() {
            if (!loopsActive || playback == null) return;
            if (engine.phase() != TimeEnginePhase.LOCKED) {
                return;
            }
            applyLockedCorrection();
            DomainThreads.postOnMainDelayed(this, CORRECT_INTERVAL_MS);
        }
    };

    /** Validates SET epoch tracking: log ideal vs local without touching the player. */
    private final Runnable driftLogLoop = new Runnable() {
        @Override
        public void run() {
            if (!loopsActive || playback == null) return;
            if (engine.phase() != TimeEnginePhase.LOCKED) {
                return;
            }
            logDriftSample();
            DomainThreads.postOnMainDelayed(this, DRIFT_LOG_INTERVAL_MS);
        }
    };

    public TimeEnginePlayerBridge(@NonNull TimeEngine engine) {
        this.engine = engine;
    }

    @Override
    public void bindPlayback(@Nullable PlaybackStateRepository repo) {
        attachPlayback(repo);
    }

    @Override
    public void unbindPlayback() {
        attachPlayback(null);
    }

    public void attachPlayback(@Nullable PlaybackStateRepository repo) {
        this.playback = repo;
    }

    public void reset() {
        loopsActive = false;
        DomainThreads.removeCallbacks(armLoop);
        DomainThreads.removeCallbacks(correctLoop);
        DomainThreads.removeCallbacks(driftLogLoop);
        DomainThreads.removeAllMainCallbacks();
        forceSilent();
        lastMediaUrl = null;
        lastScheduleId = -1L;
        releasePosted = false;
        metaReadyNotified = false;
        lastArmSeekMonoMs = 0;
        armedSinceMonoMs = 0;
        lastStaleMonoMs = 0;
        lockedSinceMonoMs = 0;
        frozenReleaseMonoMs = -1L;
        lastAppliedRate = 1.0f;
        readyForUi.postValue(false);
        engine.stopSession();
    }

    public void onSessionStart() {
        // reset() already stops session; start clean once
        if (loopsActive) {
            reset();
        } else {
            DomainThreads.removeCallbacks(armLoop);
            DomainThreads.removeCallbacks(correctLoop);
            DomainThreads.removeAllMainCallbacks();
            lastMediaUrl = null;
            lastScheduleId = -1L;
            releasePosted = false;
            metaReadyNotified = false;
            lastArmSeekMonoMs = 0;
            armedSinceMonoMs = 0;
            lastStaleMonoMs = 0;
            lockedSinceMonoMs = 0;
            frozenReleaseMonoMs = -1L;
            lastAppliedRate = 1.0f;
            readyForUi.postValue(false);
            engine.stopSession();
        }
        loopsActive = true;
        engine.startSession();
    }

    @MainThread
    @Override
    public void onAnchor(@NonNull TimeAnchor anchor) {
        DomainThreads.assertMain("TimeEnginePlayerBridge.onAnchor");
        if (!loopsActive) {
            loopsActive = true;
            engine.startSession();
        }
        engine.applySchedule(anchor);

        if (playback == null) {
            PartyLog.w("TimeEnginePlayerBridge", "onAnchor: playback repo null — attachPlayback first");
            return;
        }

        try {
            playback.updatePartyMetadata(
                    anchor.title, anchor.artist, anchor.album, anchor.durationMs);
        } catch (Exception e) {
            PartyLog.w("TimeEnginePlayerBridge", "metadata: " + e.getMessage());
        }

        boolean newMedia = anchor.hasMedia()
                && (lastMediaUrl == null || !lastMediaUrl.equals(anchor.mediaUrl));
        boolean scheduleAdvanced = anchor.scheduleId > 0 && anchor.scheduleId != lastScheduleId;

        if (newMedia) {
            lastMediaUrl = anchor.mediaUrl;
            lastScheduleId = anchor.scheduleId;
            releasePosted = false;
            metaReadyNotified = false;
            readyForUi.postValue(false);
            resetBiasLearning();
            beginBuffer(anchor);
            return;
        }

        if (scheduleAdvanced) {
            lastScheduleId = anchor.scheduleId;
            resetBiasLearning();
        }

        TimeEnginePhase phase = engine.phase();

        // Still preparing — only refresh schedule math, never STALE-thrash
        if (phase == TimeEnginePhase.LOADING
                || phase == TimeEnginePhase.BUFFERING
                || phase == TimeEnginePhase.ARMED) {
            if (!anchor.isPlaying) {
                forceSilent();
            }
            // Keep arm loop alive
            if (phase == TimeEnginePhase.ARMED) {
                DomainThreads.removeCallbacks(armLoop);
                DomainThreads.runOnMain(armLoop);
            }
            return;
        }

        if (phase == TimeEnginePhase.IDLE && anchor.hasMedia()) {
            beginBuffer(anchor);
            return;
        }

        if (phase == TimeEnginePhase.LOCKED) {
            if (!anchor.isPlaying) {
                // Host paused — hard stop, no seeks
                forceSilent();
                return;
            }
            // Host resumed while we were paused
            if (!safePlaying()) {
                try {
                    guardedPlay();
                    PartyLog.i("TimeEnginePlayerBridge", "LOCKED resume play");
                } catch (Exception e) {
                    PartyLog.w("TimeEnginePlayerBridge", "resume play failed: " + e.getMessage());
                }
            }
            // Heartbeat only refreshes ideal math. correctLoop no-ops when aligned.
            // Full re-arm only on huge host jump (scrub / track change residue).
            if (scheduleAdvanced) {
                long local = safePos();
                long drift = Math.abs(engine.driftMs(local));
                if (drift >= TimeEngine.REARM_DRIFT_MS) {
                    rearmOnce(anchor, "host-jump drift=" + drift);
                }
            }
            return;
        }

        if (phase == TimeEnginePhase.STALE) {
            // Prefer returning to LOCKED free-run without a full silent re-arm
            if (anchor.isPlaying && anchor.hasMedia()) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastStaleMonoMs > 1_500L) {
                    lastStaleMonoMs = now;
                    try {
                        long ideal = engine.idealTrackPositionMs();
                        if (ideal >= 0) guardedSeek(ideal);
                        guardedSpeed(1.0f);
                        guardedPlay();
                        lockedSinceMonoMs = now;
                        engine.setPhase(TimeEnginePhase.LOCKED);
                        DomainThreads.removeCallbacks(correctLoop);
                        DomainThreads.postOnMainDelayed(correctLoop, LOCKED_GRACE_MS);
                        PartyLog.i("TimeEnginePlayerBridge", "STALE→LOCKED free-run ideal=" + ideal);
                    } catch (Exception e) {
                        rearmOnce(anchor, "stale-recovery");
                    }
                }
            }
        }
    }

    private void beginBuffer(@NonNull TimeAnchor anchor) {
        engine.setPhase(TimeEnginePhase.LOADING);
        forceSilent();
        releasePosted = false;

        // Park at live ideal (host position + elapsed), NOT the 4s lookahead target.
        // Parking at targetPosition made local stuck at 0 and forced noisy arm-timeouts.
        long ideal = engine.idealTrackPositionMs();
        long parkAt = ideal >= 0 ? ideal : Math.max(0L, anchor.positionMs);
        long until = engine.msUntilRelease();

        PartyLog.i("TimeEnginePlayerBridge", "beginBuffer url=" + shortUrl(anchor.mediaUrl)
                + " parkAt=" + parkAt
                + " ideal=" + ideal
                + " untilRelease=" + until
                + " playing=" + anchor.isPlaying);

        try {
            playback.playPartyStream(
                    anchor.mediaUrl,
                    anchor.trackId,
                    anchor.title,
                    anchor.artist,
                    anchor.album,
                    parkAt,
                    false
            );
            lastArmSeekMonoMs = SystemClock.elapsedRealtime();
        } catch (Exception e) {
            PartyLog.e("TimeEnginePlayerBridge", "playPartyStream failed", e);
            engine.setPhase(TimeEnginePhase.STALE);
            lastStaleMonoMs = SystemClock.elapsedRealtime();
            return;
        }

        engine.setPhase(TimeEnginePhase.BUFFERING);
        DomainThreads.postOnMainDelayed(() -> {
            if (!loopsActive || playback == null) return;
            if (engine.phase() != TimeEnginePhase.BUFFERING
                    && engine.phase() != TimeEnginePhase.LOADING) {
                return;
            }
            engine.setPhase(TimeEnginePhase.ARMED);
            long now = SystemClock.elapsedRealtime();
            armedSinceMonoMs = now;
            // Freeze deadline once — host heartbeats must not push it forever
            long liveUntil = engine.msUntilRelease();
            if (liveUntil < 0 || liveUntil > MAX_FROZEN_WAIT_MS) {
                liveUntil = Math.min(MAX_FROZEN_WAIT_MS,
                        Math.max(800L, anchor.lookaheadMs > 0
                                ? Math.min(anchor.lookaheadMs, MAX_FROZEN_WAIT_MS)
                                : 3_000L));
            }
            frozenReleaseMonoMs = now + liveUntil;
            if (anchor.hasTitle()) metaReadyNotified = true;
            releasePosted = false;
            DomainThreads.removeCallbacks(armLoop);
            DomainThreads.runOnMain(armLoop);
            PartyLog.i("TimeEnginePlayerBridge", "ARMED frozenReleaseIn=" + liveUntil
                    + "ms liveUntil=" + engine.msUntilRelease()
                    + " ideal=" + engine.idealTrackPositionMs());
        }, BUFFER_SETTLE_MS);
    }

    /**
     * One controlled re-arm (not per-frame).
     */
    private void rearmOnce(@NonNull TimeAnchor anchor, @NonNull String reason) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastStaleMonoMs < 800L && engine.phase() == TimeEnginePhase.STALE) {
            return;
        }
        lastStaleMonoMs = now;
        engine.setPhase(TimeEnginePhase.STALE);
        forceSilent();

        long ideal = engine.idealTrackPositionMs();
        if (ideal < 0) ideal = Math.max(0L, anchor.positionMs);

        long sinceSeek = now - lastArmSeekMonoMs;
        if (sinceSeek >= ARM_SEEK_COOLDOWN_MS) {
            try {
                guardedSeek(ideal);
                guardedSpeed(1.0f);
                lastArmSeekMonoMs = now;
                engine.markSeekApplied();
            } catch (Exception e) {
                PartyLog.w("TimeEnginePlayerBridge", "rearm seek: " + e.getMessage());
            }
        }

        releasePosted = false;
        engine.setPhase(TimeEnginePhase.ARMED);
        long now2 = SystemClock.elapsedRealtime();
        armedSinceMonoMs = now2;
        // Short re-arm window after recovery (do not wait full lookahead again)
        frozenReleaseMonoMs = now2 + SEEK_SETTLE_MS;
        DomainThreads.removeCallbacks(armLoop);
        DomainThreads.postOnMainDelayed(armLoop, SEEK_SETTLE_MS);
        PartyLog.i("TimeEnginePlayerBridge", "rearm (" + reason + ") ideal=" + ideal);
    }

    private void tryRelease() {
        if (releasePosted || playback == null) return;
        TimeAnchor a = engine.latestAnchor();
        if (a == null) {
            DomainThreads.postOnMainDelayed(armLoop, ARM_POLL_MS);
            return;
        }

        if (!a.isPlaying) {
            forceSilent();
            DomainThreads.postOnMainDelayed(armLoop, 250);
            return;
        }

        long now = SystemClock.elapsedRealtime();
        long sinceSeek = now - lastArmSeekMonoMs;
        long ideal = engine.idealTrackPositionMs();
        long local = safePos();

        // Seek still settling — wait
        if (sinceSeek < SEEK_SETTLE_MS) {
            DomainThreads.postOnMainDelayed(armLoop, SEEK_SETTLE_MS - sinceSeek);
            return;
        }

        if (ideal < 0) {
            DomainThreads.postOnMainDelayed(armLoop, ARM_POLL_MS);
            return;
        }

        long drift = Math.abs(local - ideal);
        long armedFor = armedSinceMonoMs > 0 ? now - armedSinceMonoMs : 0;

        // local==0 often means Media3 has not reported position yet — wait, do not spam seek
        if (local <= 0 && armedFor < 2_500L) {
            DomainThreads.postOnMainDelayed(armLoop, ARM_POLL_MS);
            return;
        }

        // Far from ideal: at most one seek every ARM_SEEK_COOLDOWN, then wait
        if (drift > RELEASE_TOLERANCE_MS) {
            if (local > 0 && now - lastArmSeekMonoMs >= ARM_SEEK_COOLDOWN_MS) {
                try {
                    long seekTo = ideal;
                    if (a.durationMs > 0) {
                        seekTo = Math.min(seekTo, a.durationMs);
                    }
                    guardedSeek(Math.max(0L, seekTo));
                    lastArmSeekMonoMs = now;
                    engine.markSeekApplied();
                    PartyLog.d("TimeEnginePlayerBridge", "arm seek local=" + local + " → " + seekTo
                            + " ideal=" + ideal);
                } catch (Exception e) {
                    PartyLog.w("TimeEnginePlayerBridge", "arm seek failed: " + e.getMessage());
                }
            }
            // Only force-release if host is playing and we have waited long enough
            if (a.isPlaying && armedFor > ARM_TIMEOUT_MS) {
                PartyLog.w("TimeEnginePlayerBridge", "arm timeout — force release local="
                        + local + " ideal=" + ideal);
                doRelease(ideal);
                return;
            }
            DomainThreads.postOnMainDelayed(armLoop, ARM_POLL_MS);
            return;
        }

        doRelease(ideal);
    }

    private void doRelease(long ideal) {
        if (releasePosted || playback == null) return;
        releasePosted = true;
        DomainThreads.removeCallbacks(armLoop);

        try {
            // Only seek if clearly off; avoid double-seek click at unlock
            long local = safePos();
            if (ideal >= 0 && (local <= 0 || Math.abs(local - ideal) > 400L)) {
                guardedSeek(ideal);
                lastArmSeekMonoMs = SystemClock.elapsedRealtime();
            }
            guardedSpeed(1.0f);
            lastAppliedRate = 1.0f;
            guardedPlay();
        } catch (Exception e) {
            PartyLog.e("TimeEnginePlayerBridge", "release play failed", e);
            releasePosted = false;
            engine.setPhase(TimeEnginePhase.STALE);
            lastStaleMonoMs = SystemClock.elapsedRealtime();
            DomainThreads.postOnMainDelayed(armLoop, 1_000L);
            return;
        }

        lockedSinceMonoMs = SystemClock.elapsedRealtime();
        engine.setPhase(TimeEnginePhase.LOCKED);
        readyForUi.postValue(true);
        metaReadyNotified = true;
        DomainThreads.removeCallbacks(correctLoop);
        DomainThreads.removeCallbacks(driftLogLoop);
        // Start correction after grace so first seconds are clean audio
        DomainThreads.postOnMainDelayed(correctLoop, LOCKED_GRACE_MS);
        // Epoch validation logger (does not seek / pause)
        DomainThreads.postOnMainDelayed(driftLogLoop, DRIFT_LOG_INTERVAL_MS);
        PartyLog.i("TimeEnginePlayerBridge", "RELEASE ok ideal=" + ideal
                + " local=" + safePos()
                + " mono=" + SystemClock.elapsedRealtime());
        logDriftSample();
    }

    /**
     * SET free-run sample while LOCKED. Filter: {@code PartyFlow} or text {@code SET}.
     * <pre>
     * SET drift local=… ideal=… delta=… epochAgeMs=… offsetMs=… scheduleId=…
     * </pre>
     * delta = local − ideal (positive = guest ahead of host timeline).
     */
    private void logDriftSample() {
        try {
            TimeAnchor a = engine.latestAnchor();
            long local = safePos();
            long ideal = engine.idealTrackPositionMs();
            long delta = (ideal >= 0 && local >= 0) ? (local - ideal) : 0L;
            boolean epoch = a != null && a.hasEpoch();
            long epochMedia = a != null ? a.epochMediaMs : -1L;
            long epochServer = a != null ? a.epochServerMs : -1L;
            boolean hostPlaying = a != null && a.isPlaying;
            boolean localPlaying = safePlaying();
            long serverNow = engine.estimatedServerNowMs();
            long epochAge = (epoch && epochServer >= 0)
                    ? (serverNow - epochServer) : -1L;
            long offsetMs = com.giga.tech1000.heartbeatz.architecture.party.PartyServerClock
                    .get().getOffsetMs();
            boolean clockReady = com.giga.tech1000.heartbeatz.architecture.party.PartyServerClock
                    .get().isReady();

            PartyLog.i("SET", "drift"
                    + " local=" + local
                    + " ideal=" + ideal
                    + " delta=" + delta
                    + " absDelta=" + Math.abs(delta)
                    + " hasEpoch=" + epoch
                    + " epochMedia=" + epochMedia
                    + " epochServer=" + epochServer
                    + " epochAgeMs=" + epochAge
                    + " hostPlay=" + hostPlaying
                    + " localPlay=" + localPlaying
                    + " phase=" + engine.phase()
                    + " scheduleId=" + (a != null ? a.scheduleId : -1)
                    + " clockReady=" + clockReady
                    + " offsetMs=" + offsetMs
                    + " lagBias=" + engine.getLagCompensationMs()
                    + " serverNow=" + serverNow
                    + " mono=" + SystemClock.elapsedRealtime());

            // Learn steady lag while free-running (no seeks). Negative delta =
            // guest behind ideal → bias pulls ideal earlier.
            if (hostPlaying && localPlaying && epoch
                    && engine.phase() == TimeEnginePhase.LOCKED
                    && lockedSinceMonoMs > 0
                    && SystemClock.elapsedRealtime() - lockedSinceMonoMs > LOCKED_GRACE_MS) {
                maybeLearnBias(delta);
            }
        } catch (Exception e) {
            PartyLog.w("TimeEnginePlayerBridge", "drift log failed: " + e.getMessage());
        }
    }

    private void resetBiasLearning() {
        biasSumDelta = 0;
        biasSampleCount = 0;
        lastBiasApplyMonoMs = 0;
        engine.setLagCompensationMs(0);
        PartyLog.d("SET", "bias reset");
    }

    /**
     * After several stable LOCKED samples, fold mean(delta) into lag bias so
     * ideal aligns with local without seeking (no click/glitch).
     */
    private void maybeLearnBias(long delta) {
        long now = SystemClock.elapsedRealtime();
        // Don't learn too often
        if (now - lastBiasApplyMonoMs < 12_000L && biasSampleCount == 0) {
            // allow collecting after previous apply
        }
        if (Math.abs(delta) > BIAS_MAX_ABS_MS) {
            // huge jump (seek/track change) — reset window
            biasSumDelta = 0;
            biasSampleCount = 0;
            return;
        }
        biasSumDelta += delta;
        biasSampleCount++;
        if (biasSampleCount < BIAS_SAMPLE_TARGET) return;
        if (now - lastBiasApplyMonoMs < 12_000L) {
            biasSumDelta = 0;
            biasSampleCount = 0;
            return;
        }

        long mean = biasSumDelta / biasSampleCount;
        biasSumDelta = 0;
        biasSampleCount = 0;
        long abs = Math.abs(mean);
        if (abs < BIAS_MIN_ABS_MS || abs > BIAS_MAX_ABS_MS) return;

        // Step toward cancelling bias: ideal_new ≈ ideal + mean when lagComp += mean
        long step = mean;
        if (step > BIAS_STEP_CAP_MS) step = BIAS_STEP_CAP_MS;
        if (step < -BIAS_STEP_CAP_MS) step = -BIAS_STEP_CAP_MS;

        long next = engine.getLagCompensationMs() + step;
        engine.setLagCompensationMs(next);
        lastBiasApplyMonoMs = now;
        PartyLog.i("SET", "biasLearn meanDelta=" + mean
                + " step=" + step
                + " lagBias=" + engine.getLagCompensationMs());
    }

    /**
     * Locked-state sync tick. When guest matches host ideal → no player calls.
     * Only rate / in-place seek / re-arm when drift exceeds thresholds.
     */
    private void applyLockedCorrection() {
        if (playback == null) return;
        if (engine.phase() != TimeEnginePhase.LOCKED) return;

        TimeAnchor a = engine.latestAnchor();
        if (a == null) return;

        // Host paused — stop and stay LOCKED (do not STALE-thrash)
        if (!a.isPlaying) {
            forceSilent();
            return;
        }

        // Free-run while LOCKED: do not mute on packet gaps. STALE mute was the
        // main source of click/glitch noise when Firebase heartbeats lagged.
        long now = SystemClock.elapsedRealtime();
        if (engine.isScheduleStale()) {
            // Soft: keep playing; wait for next host packet without tearing down
            PartyLog.d("TimeEnginePlayerBridge", "schedule gap while locked — free-run");
            ensurePlayingOnce(now);
            return;
        }

        // Grace after unlock
        if (lockedSinceMonoMs > 0 && now - lockedSinceMonoMs < LOCKED_GRACE_MS) {
            ensurePlayingOnce(now);
            return;
        }

        long local = safePos();
        if (local <= 0) {
            ensurePlayingOnce(now);
            return;
        }

        boolean playing = safePlaying();
        // Tell decideCorrection we are "playing" if host wants play — avoids
        // transport thrash while Media3 is still buffering (isPlaying=false).
        TimeEngine.Correction c = engine.decideCorrection(local, playing || a.isPlaying);

        switch (c.kind) {
            case NONE:
            case RATE:
            case TRANSPORT:
                if (lastAppliedRate != 1.0f) {
                    try {
                        guardedSpeed(1.0f);
                        lastAppliedRate = 1.0f;
                    } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "playback probe failed", e);
        }
                }
                if (a.isPlaying) ensurePlayingOnce(now);
                break;

            case HARD_SEEK:
                // Rare: only on large drift. Stay LOCKED — no mute/re-buffer.
                try {
                    if (c.idealPositionMs >= 0) {
                        guardedSeek(c.idealPositionMs);
                        engine.markSeekApplied();
                    }
                    guardedSpeed(1.0f);
                    lastAppliedRate = 1.0f;
                    ensurePlayingOnce(now);
                    PartyLog.i("TimeEnginePlayerBridge", "in-place seek drift=" + c.driftMs
                            + " → " + c.idealPositionMs);
                } catch (Exception e) {
                    PartyLog.w("TimeEnginePlayerBridge", "in-place seek failed: " + e.getMessage());
                }
                break;

            case STALE:
                // Free-run. Recompute live ideal (never seek to a stale snapshot).
                // Only correct if still far from *current* ideal after cooldown.
                long liveIdeal = engine.idealTrackPositionMs();
                if (liveIdeal >= 0
                        && Math.abs(local - liveIdeal) > HARD_DRIFT_HINT_MS
                        && (now - lastPlayRequestMonoMs) >= 5_000L) {
                    try {
                        guardedSeek(liveIdeal);
                        engine.markSeekApplied();
                        lastPlayRequestMonoMs = now;
                        PartyLog.i("SET", "soft recover seek liveIdeal=" + liveIdeal
                                + " localWas=" + local);
                    } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "playback probe failed", e);
        }
                } else {
                    PartyLog.d("SET", "stale-path free-run local=" + local
                            + " liveIdeal=" + liveIdeal);
                }
                ensurePlayingOnce(now);
                break;
        }
    }

    private static final long HARD_DRIFT_HINT_MS = 1_200L;
    private static final long PLAY_REQUEST_COOLDOWN_MS = 1_200L;
    private long lastPlayRequestMonoMs;

    /** At most one play() per cooldown — stops LOCKED resume spam / audio glitches. */
    private void ensurePlayingOnce(long nowMono) {
        if (playback == null) return;
        if (nowMono - lastPlayRequestMonoMs < PLAY_REQUEST_COOLDOWN_MS) return;
        try {
            if (!playback.isPlayingSync()) {
                guardedPlay();
                lastPlayRequestMonoMs = nowMono;
            }
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "playback probe failed", e);
        }
    }

    private void forceSilent() {
        if (playback == null) return;
        try {
            guardedPause();
            guardedSpeed(1.0f);
            lastPlayRequestMonoMs = 0;
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "playback probe failed", e);
        }
    }

    private long safePos() {
        try {
            return playback != null ? playback.getCurrentPositionSync() : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    private boolean safePlaying() {
        try {
            return playback != null && playback.isPlayingSync();
        } catch (Exception e) {
            return false;
        }
    }

    @NonNull
    private static String shortUrl(@Nullable String url) {
        if (url == null) return "null";
        int n = url.length();
        return n <= 48 ? url : ("…" + url.substring(n - 40));
    }

    @NonNull
    public LiveData<Boolean> getReadyForUi() {
        return readyForUi;
    }

    public boolean isMetaReady() {
        TimeAnchor a = engine.latestAnchor();
        return metaReadyNotified && a != null && a.hasTitle() && a.hasMedia();
    }

    public boolean shouldOutputAudio() {
        return engine.shouldOutputAudio();
    }
    // ── Playhead authority gates (Standard SET only) ─────────────────────

    private boolean transportAllowed() {
        return PartyPlayheadAuthority.get().allowsGuestSetMedia3Transport();
    }

    private void guardedSeek(long positionMs) {
        if (!transportAllowed() || playback == null) {
            if (!transportAllowed()) {
                PartyLog.d("TimeEnginePlayerBridge", "seek blocked mode="
                        + PartyPlayheadAuthority.get().mode());
            }
            return;
        }
        if (!DomainThreads.isMainThread()) {
            final long pos = positionMs;
            DomainThreads.runOnMainAtFront(() -> guardedSeek(pos));
            return;
        }
        DomainThreads.assertMain("TimeEnginePlayerBridge.guardedSeek");
        try {
            playback.seekTo(positionMs);
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "seek to " + positionMs, e);
        }
    }

    private void guardedPlay() {
        if (!transportAllowed() || playback == null) return;
        if (!DomainThreads.isMainThread()) {
            DomainThreads.runOnMainAtFront(this::guardedPlay);
            return;
        }
        DomainThreads.assertMain("TimeEnginePlayerBridge.guardedPlay");
        try {
            if (!playback.isPlayingSync()) {
                playback.play();
            }
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "play", e);
        }
    }

    private void guardedPause() {
        if (!transportAllowed() || playback == null) return;
        if (!DomainThreads.isMainThread()) {
            DomainThreads.runOnMainAtFront(this::guardedPause);
            return;
        }
        DomainThreads.assertMain("TimeEnginePlayerBridge.guardedPause");
        try {
            playback.pause();
            playback.setPlaybackSpeed(1.0f);
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "pause", e);
        }
    }

    private void guardedSpeed(float rate) {
        if (!transportAllowed() || playback == null) return;
        try {
            playback.setPlaybackSpeed(rate);
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "TimeEnginePlayerBridge", "setPlaybackSpeed " + rate, e);
        }
    }

    @Override
    public void stop() {
        reset();
    }


}
