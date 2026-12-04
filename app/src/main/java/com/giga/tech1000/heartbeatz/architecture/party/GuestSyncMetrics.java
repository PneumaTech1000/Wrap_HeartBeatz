package com.giga.tech1000.heartbeatz.architecture.party;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeEngine;
import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeEnginePhase;

/**
 * Guest-side SET quality / ideal metrics (hysteresis). Extracted from PartyLiveBridge.
 */
public final class GuestSyncMetrics {

    private final MutableLiveData<Long> idealPositionLive = new MutableLiveData<>(0L);
    private final MutableLiveData<PartySyncQuality> syncQualityLive =
            new MutableLiveData<>(PartySyncQuality.UNKNOWN);

    @NonNull
    public LiveData<Long> getIdealPosition() {
        return idealPositionLive;
    }

    @NonNull
    public LiveData<PartySyncQuality> getSyncQuality() {
        return syncQualityLive;
    }

    public void reset() {
        idealPositionLive.postValue(0L);
        syncQualityLive.postValue(PartySyncQuality.UNKNOWN);
    }

    public void onGuestPacket(
            @NonNull PartyPlaybackSync sync,
            @NonNull TimeEngine timeEngine,
            long localPositionMs,
            long monoRecv) {
        long ideal = timeEngine.idealTrackPositionMs();
        idealPositionLive.postValue(ideal);

        PartyServerClock clock = PartyServerClock.get();
        long serverNow = clock.isReady() ? clock.serverNowMs() : -1L;
        long epochAge = (sync.hasEpoch() && serverNow > 0)
                ? (serverNow - sync.epochServerMs) : -1L;
        long delta = (ideal >= 0 && localPositionMs >= 0) ? (localPositionMs - ideal) : 0L;

        TimeEnginePhase phase = timeEngine.phase();
        boolean buffering = phase == TimeEnginePhase.LOADING
                || phase == TimeEnginePhase.BUFFERING
                || phase == TimeEnginePhase.ARMED
                || phase == TimeEnginePhase.IDLE;
        PartySyncQuality q = PartySyncQuality.fromDeltaMs(delta, sync.isPlaying, buffering);
        PartySyncQuality prevQ = syncQualityLive.getValue();
        if (prevQ == PartySyncQuality.TIGHT && q == PartySyncQuality.SOFT
                && Math.abs(delta) < 220L) {
            q = PartySyncQuality.TIGHT;
        } else if (prevQ == PartySyncQuality.SOFT && q == PartySyncQuality.DRIFTING
                && Math.abs(delta) < 900L) {
            q = PartySyncQuality.SOFT;
        }
        if (q != prevQ) {
            syncQualityLive.postValue(q);
        }

        PartyLog.i("SET", "guestRx"
                + " scheduleId=" + sync.scheduleId
                + " playing=" + sync.isPlaying
                + " pos=" + sync.positionMs
                + " media=" + mediaKind(sync.mediaUrl)
                + " lan=" + (sync.lanMediaUrl != null)
                + " epochMedia=" + sync.epochMediaMs
                + " epochServer=" + sync.epochServerMs
                + " epochAgeMs=" + epochAge
                + " hasEpoch=" + sync.hasEpoch()
                + " ideal=" + ideal
                + " local=" + localPositionMs
                + " delta=" + delta
                + " quality=" + q
                + " phase=" + phase
                + " monoRecv=" + monoRecv
                + " agePacket=" + (SystemClock.elapsedRealtime() - monoRecv));
    }

    @NonNull
    private static String mediaKind(@Nullable String url) {
        if (url == null) return "none";
        if (url.startsWith("http://192.") || url.startsWith("http://10.")) return "LAN";
        if (url.startsWith("http")) return "cloud";
        return "local";
    }
}
