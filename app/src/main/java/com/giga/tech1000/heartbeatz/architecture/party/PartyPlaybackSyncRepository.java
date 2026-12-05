package com.giga.tech1000.heartbeatz.architecture.party;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;
import java.util.HashMap;
import java.util.Map;

/**
 * Firebase delivery for SET anchors under {@code parties/{id}/sync}.
 * <p>
 * Epoch keys are written only when {@link PartyPlaybackSync#writeEpoch} is true.
 * Heartbeats omit them so {@code epochMediaMs}/{@code epochServerMs} stay sticky.
 * <p>
 * <b>Session isolation:</b> LiveData is cleared when switching or stopping parties.
 * Snapshots are ignored if they do not match {@link #activePartyId()}.
 */
public class PartyPlaybackSyncRepository {
    private final FirebaseDatabase db = FirebaseDatabase.getInstance();
    private final MutableLiveData<PartyPlaybackSync> syncLive = new MutableLiveData<>(null);

    @Nullable private DatabaseReference syncRef;
    @Nullable private ValueEventListener listener;
    @Nullable private volatile String activePartyId;

    @NonNull
    public LiveData<PartyPlaybackSync> getSync() {
        return syncLive;
    }

    @Nullable
    public String activePartyId() {
        return activePartyId;
    }

    /** Snapshot only if it belongs to {@code partyId}. */
    @Nullable
    public PartyPlaybackSync getSyncForParty(@NonNull String partyId) {
        if (!partyId.equals(activePartyId)) return null;
        return syncLive.getValue();
    }

    public void observeParty(@NonNull String partyId) {
        stopObserving(true);
        activePartyId = partyId;
        // Synchronous clear on main so getValue() cannot return the previous party.
        DomainThreads.runOnMain(() -> syncLive.setValue(null));

        final String boundPartyId = partyId;
        syncRef = db.getReference(PartyFirebasePaths.PARTIES)
                .child(partyId)
                .child(PartyFirebasePaths.SYNC);
        listener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!boundPartyId.equals(activePartyId)) {
                    PartyLog.d("PartyPlaybackSyncRepository",
                            "ignore sync snapshot party=" + boundPartyId
                                    + " active=" + activePartyId);
                    return;
                }
                PartyPlaybackSync s = snapshot.getValue(PartyPlaybackSync.class);
                if (s != null) {
                    s.receivedAtDeviceMs = System.currentTimeMillis();
                    if (s.epochServerMs == 0 && s.epochMediaMs == 0
                            && !snapshot.hasChild("epochServerMs")) {
                        s.epochServerMs = -1L;
                        s.epochMediaMs = -1L;
                    }
                }
                syncLive.postValue(s);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.w("PartyPlaybackSyncRepository",
                        "sync observe cancelled: " + error.getMessage());
            }
        };
        syncRef.addValueEventListener(listener);
        PartyLog.d("PartyPlaybackSyncRepository", "observing party=" + partyId);
    }

    public void stopObserving() {
        stopObserving(true);
    }

    public void stopObserving(boolean clearCache) {
        if (syncRef != null && listener != null) {
            try {
                syncRef.removeEventListener(listener);
            } catch (Exception e) {
                PartyLog.w("PartyPlaybackSyncRepository", "remove listener failed", e);
            }
        }
        listener = null;
        syncRef = null;
        activePartyId = null;
        if (clearCache) {
            DomainThreads.runOnMain(() -> syncLive.setValue(null));
        }
    }

    public void publishHostSync(@NonNull String partyId, @NonNull PartyPlaybackSync sync) {
        Map<String, Object> map = new HashMap<>();
        putIfPresent(map, "objectKey", sync.objectKey);
        putIfPresent(map, "mediaUrl", sync.mediaUrl);
        putIfPresent(map, "lanMediaUrl", sync.lanMediaUrl);
        putIfPresent(map, "trackId", sync.trackId);
        putIfPresent(map, "title", sync.title);
        putIfPresent(map, "artist", sync.artist);
        putIfPresent(map, "album", sync.album);
        map.put("scheduleId", sync.scheduleId);
        map.put("positionMs", sync.positionMs);
        map.put("targetPositionMs", sync.targetPositionMs);
        map.put("lookaheadMs", sync.lookaheadMs > 0
                ? sync.lookaheadMs
                : PartyPlaybackSync.DEFAULT_LOOKAHEAD_MS);
        map.put("isPlaying", sync.isPlaying);
        map.put("durationMs", sync.durationMs);
        map.put("hostMonoMs", sync.hostMonoMs);
        map.put("targetHostMonoMs", sync.targetHostMonoMs);
        map.put("updatedAt", ServerValue.TIMESTAMP);

        if (sync.writeEpoch) {
            map.put("epochMediaMs", Math.max(0L, sync.epochMediaMs >= 0
                    ? sync.epochMediaMs
                    : sync.positionMs));
            if (sync.epochServerMs >= 0) {
                map.put("epochServerMs", sync.epochServerMs);
            } else {
                map.put("epochServerMs", ServerValue.TIMESTAMP);
            }
        }

        db.getReference(PartyFirebasePaths.PARTIES)
                .child(partyId)
                .child(PartyFirebasePaths.SYNC)
                .updateChildren(map)
                .addOnFailureListener(e ->
                        PartyLog.e("PartyPlaybackSyncRepository", "publish sync failed", e));
    }

    private static void putIfPresent(
            @NonNull Map<String, Object> map,
            @NonNull String key,
            @Nullable String value) {
        if (value != null && !value.isEmpty()) {
            map.put(key, value);
        }
    }

    public void clearSync(@NonNull String partyId) {
        db.getReference(PartyFirebasePaths.PARTIES)
                .child(partyId)
                .child(PartyFirebasePaths.SYNC)
                .removeValue();
    }
}
