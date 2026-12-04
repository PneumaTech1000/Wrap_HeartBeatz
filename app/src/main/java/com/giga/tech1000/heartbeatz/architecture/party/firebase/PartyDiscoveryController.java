package com.giga.tech1000.heartbeatz.architecture.party.firebase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;
import com.giga.tech1000.party_mode.model.PartyHost;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.Query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Firebase RTDB discovery under {@code /party_discovery} (no secrets).
 * Owns only the child listener + discovered list LiveData.
 */
public final class PartyDiscoveryController {

    public interface PartyValidator {
        @Nullable
        PartyHost validate(@Nullable PartyHost party, @Nullable String snapshotKey);
    }

    private final DatabaseReference partiesRef;
    private final PartyValidator validator;
    private final Consumer<String> errorSink;
    private final MutableLiveData<List<PartyHost>> discovered =
            new MutableLiveData<>(new ArrayList<>());
    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();
    private final AtomicBoolean discovering = new AtomicBoolean(false);
    @Nullable private ChildEventListener partiesListener;

    public PartyDiscoveryController(
            @NonNull DatabaseReference partiesRef,
            @NonNull PartyValidator validator,
            @NonNull Consumer<String> errorSink) {
        this.partiesRef = partiesRef;
        this.validator = validator;
        this.errorSink = errorSink;
    }

    public void start() {
        if (discovering.getAndSet(true)) {
            PartyLog.d("PartyDiscovery", "already discovering");
            return;
        }
        PartyLog.d("PartyDiscovery", "start");
        stopListenerOnly();

        Query query = partiesRef.orderByChild("timestamp").limitToLast(50);
        partiesListener = new ChildEventListener() {
            @Override
            public void onChildAdded(@NonNull DataSnapshot snapshot, @Nullable String previousChildName) {
                handleUpsert(snapshot);
            }

            @Override
            public void onChildChanged(@NonNull DataSnapshot snapshot, @Nullable String previousChildName) {
                handleUpsert(snapshot);
            }

            @Override
            public void onChildRemoved(@NonNull DataSnapshot snapshot) {
                try {
                    PartyHost party = snapshot.getValue(PartyHost.class);
                    if (party != null) {
                        updateList(party, false);
                    } else if (snapshot.getKey() != null) {
                        removeById(snapshot.getKey());
                    }
                } catch (Exception e) {
                    PartyLog.e("PartyDiscovery", "onChildRemoved failed", e);
                }
            }

            @Override
            public void onChildMoved(@NonNull DataSnapshot snapshot, @Nullable String previousChildName) {
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.e("PartyDiscovery", "cancelled: " + error.getMessage());
                errorSink.accept("Discovery failed: " + error.getMessage());
                discovering.set(false);
            }
        };
        query.addChildEventListener(partiesListener);
    }

    public void stop() {
        discovering.set(false);
        stopListenerOnly();
        discovered.postValue(new ArrayList<>());
        lastSeen.clear();
        PartyLog.d("PartyDiscovery", "stop");
    }

    private void stopListenerOnly() {
        if (partiesListener != null) {
            try {
                partiesRef.removeEventListener(partiesListener);
            } catch (Exception e) {
                PartyLog.w("PartyDiscovery", "remove listener failed", e);
            }
            partiesListener = null;
        }
    }

    private void handleUpsert(@NonNull DataSnapshot snapshot) {
        try {
            PartyHost party = snapshot.getValue(PartyHost.class);
            party = validator.validate(party, snapshot.getKey());
            if (party != null) {
                updateList(party, true);
                if (party.getPartyId() != null) {
                    lastSeen.put(party.getPartyId(), System.currentTimeMillis());
                }
            }
        } catch (Exception e) {
            PartyLog.e("PartyDiscovery", "upsert failed", e);
            errorSink.accept("Error processing party data");
        }
    }

    private synchronized void updateList(@NonNull PartyHost party, boolean addOrUpdate) {
        List<PartyHost> current = discovered.getValue();
        if (current == null) current = new ArrayList<>();
        else current = new ArrayList<>(current);

        boolean found = false;
        for (int i = 0; i < current.size(); i++) {
            PartyHost existing = current.get(i);
            if (existing.getPartyId() != null
                    && existing.getPartyId().equals(party.getPartyId())) {
                if (addOrUpdate) current.set(i, party);
                else current.remove(i);
                found = true;
                break;
            }
        }
        if (!found && addOrUpdate) current.add(party);
        current.sort((a, b) -> Long.compare(b.getTimestamp(), a.getTimestamp()));
        discovered.postValue(current);
    }

    private synchronized void removeById(@NonNull String partyId) {
        List<PartyHost> current = discovered.getValue();
        if (current == null || current.isEmpty()) return;
        List<PartyHost> next = new ArrayList<>();
        for (PartyHost p : current) {
            if (p.getPartyId() == null || !p.getPartyId().equals(partyId)) {
                next.add(p);
            }
        }
        discovered.postValue(next);
    }

    public boolean isDiscovering() {
        return discovering.get();
    }

    @NonNull
    public LiveData<List<PartyHost>> getDiscoveredHosts() {
        return discovered;
    }

    @NonNull
    public Map<String, Long> getLastSeenTimestamps() {
        return lastSeen;
    }
}
