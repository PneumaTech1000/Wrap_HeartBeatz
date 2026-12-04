package com.giga.tech1000.heartbeatz.architecture.party;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Host-only SET publish path: heartbeat, seek-detect, quiet re-anchor, full epoch writes.
 * Keeps scheduleId / epoch sticky state out of {@link PartyLiveBridge}'s guest logic.
 *
 * @see PLAYHEAD_AUTHORITY.md
 * @see SERVER_EPOCH_TIMELINE.md
 */
public final class HostSetPublisher {

    /** Quiet position heartbeat floor. */
    public static final long MIN_PUBLISH_GAP_MS = 2_000L;
    /** Periodic force-epoch without schedule bump. */
    public static final long REANCHOR_INTERVAL_MS = 25_000L;
    /** Host scrub detection vs expected free-run. */
    public static final long SEEK_DETECT_JUMP_MS = 2_500L;

    /**
     * Live host media + transport sample for one publish.
     */
    public interface Snapshot {
        @Nullable String mediaUrl();
        @Nullable String objectKey();
        @Nullable String trackId();
        @Nullable String title();
        @Nullable String artist();
        @Nullable String album();
        @Nullable String lanMediaUrl();
        long positionMs();
        long durationMs();
        boolean isPlaying();
    }

    public interface Sink {
        void writeSync(@NonNull String partyId, @NonNull PartyPlaybackSync sync);
    }

    private final Sink sink;

    private long forceScheduleId;
    private long lastEpochMediaMs = -1L;
    private long lastEpochServerMs = -1L;
    private long lastForceEpochMonoMs;
    private long lastPublishedPos = -1L;
    private boolean lastPublishedPlaying;
    private long lastPublishMonoMs;

    public HostSetPublisher(@NonNull Sink sink) {
        this.sink = sink;
    }

    public void reset() {
        forceScheduleId = 0;
        lastEpochMediaMs = -1L;
        lastEpochServerMs = -1L;
        lastForceEpochMonoMs = 0;
        lastPublishedPos = -1L;
        lastPublishedPlaying = false;
        lastPublishMonoMs = 0;
    }

    /**
     * Heartbeat tick while hosting: seek detect → re-anchor → quiet position.
     */
    public void onHeartbeat(@NonNull String partyId, @NonNull Snapshot snap) {
        String url = snap.mediaUrl();
        if (url == null || url.isEmpty()) return;

        boolean playing = snap.isPlaying();
        long pos = snap.positionMs();
        long now = SystemClock.elapsedRealtime();

        if (playing && lastPublishedPos >= 0 && lastPublishMonoMs > 0) {
            long wall = now - lastPublishMonoMs;
            if (wall > 200L && wall < 8_000L) {
                long expected = lastPublishedPos + wall;
                long skew = Math.abs(pos - expected);
                if (skew >= SEEK_DETECT_JUMP_MS) {
                    PartyLog.i("SET", "hostSeekDetect skew=" + skew
                            + " pos=" + pos + " expected≈" + expected);
                    publishFull(partyId, snap, true, true);
                    lastForceEpochMonoMs = now;
                    return;
                }
            }
        }

        if (playing
                && lastForceEpochMonoMs > 0
                && (now - lastForceEpochMonoMs) >= REANCHOR_INTERVAL_MS) {
            PartyLog.i("SET", "hostReanchor intervalMs=" + (now - lastForceEpochMonoMs));
            publishFull(partyId, snap, true, false);
            lastForceEpochMonoMs = now;
            return;
        }

        publishPositionOnly(partyId, snap, false);
    }

    public void publishPositionOnly(
            @NonNull String partyId,
            @NonNull Snapshot snap,
            boolean forceTransport) {
        String url = snap.mediaUrl();
        if (url == null || url.isEmpty()) return;

        boolean playing = snap.isPlaying();
        long pos = snap.positionMs();
        long now = SystemClock.elapsedRealtime();

        if (!forceTransport) {
            if (now - lastPublishMonoMs < MIN_PUBLISH_GAP_MS) return;
            if (playing == lastPublishedPlaying && Math.abs(pos - lastPublishedPos) < 400) {
                return;
            }
        }

        if (forceTransport) {
            publishFull(partyId, snap, true, true);
            lastForceEpochMonoMs = now;
            return;
        }
        publishFull(partyId, snap, false, false);
    }

    /**
     * @param forceEpoch   write new epochMedia/epochServer
     * @param bumpSchedule new scheduleId (track / seek / play-pause)
     */
    public void publishFull(
            @NonNull String partyId,
            @NonNull Snapshot snap,
            boolean forceEpoch,
            boolean bumpSchedule) {
        DomainThreads.assertMain("HostSetPublisher.publishFull");
        String url = snap.mediaUrl();
        if (url == null || url.isEmpty()) {
            PartyLog.d("HostSetPublisher", "skip publish — no mediaUrl yet");
            return;
        }

        long pos = snap.positionMs();
        long dur = Math.max(0L, snap.durationMs());
        boolean isPlaying = snap.isPlaying();

        boolean needEpoch = forceEpoch || forceScheduleId == 0;
        long scheduleId;
        if (needEpoch && bumpSchedule) {
            scheduleId = PartyPlaybackSync.nextScheduleId();
            forceScheduleId = scheduleId;
        } else if (forceScheduleId == 0) {
            scheduleId = PartyPlaybackSync.nextScheduleId();
            forceScheduleId = scheduleId;
            needEpoch = true;
        } else {
            scheduleId = forceScheduleId;
        }

        PartyPlaybackSync sync = PartyPlaybackSync.schedule(
                snap.objectKey(),
                url,
                snap.trackId(),
                snap.title(),
                snap.artist(),
                snap.album(),
                pos,
                dur,
                isPlaying,
                scheduleId,
                needEpoch,
                lastEpochMediaMs,
                lastEpochServerMs);

        String lan = snap.lanMediaUrl();
        if (lan != null && !lan.isEmpty()) {
            sync.lanMediaUrl = lan;
        }

        if (needEpoch) {
            lastEpochMediaMs = sync.epochMediaMs;
            lastEpochServerMs = sync.epochServerMs;
            if (forceEpoch) {
                lastForceEpochMonoMs = SystemClock.elapsedRealtime();
            }
        }

        try {
            sink.writeSync(partyId, sync);
        } catch (Exception e) {
            PartyFailureReporter.get().hard(PartyFailureCode.SET_PUBLISH,
                    "HostSetPublisher", "writeSync", e);
            return;
        }

        lastPublishedPos = pos;
        lastPublishedPlaying = isPlaying;
        lastPublishMonoMs = SystemClock.elapsedRealtime();

        PartyLog.i("SET", "hostPub scheduleId=" + scheduleId
                + " forceEpoch=" + needEpoch
                + " bumpSched=" + bumpSchedule
                + " playing=" + isPlaying
                + " pos=" + pos
                + " epochMedia=" + sync.epochMediaMs
                + " trackId=" + (snap.trackId() != null ? snap.trackId() : "-"));
    }

    public void markForceEpochNow() {
        lastForceEpochMonoMs = SystemClock.elapsedRealtime();
    }

    public long getForceScheduleId() {
        return forceScheduleId;
    }
}
