package com.giga.tech1000.heartbeatz.architecture.party.firebase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Owns parties/{id}/members child listener and uid → display-name roster for UI.
 */
public final class PartyMemberRoster {

    private final DatabaseReference partiesRef;
    private final Consumer<String> errorSink;
    private final Function<String, String> displayNameResolver;

    private final Map<String, String> memberUidToName = new ConcurrentHashMap<>();
    private final MutableLiveData<List<String>> guestNames =
            new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<Integer> guestCount = new MutableLiveData<>(0);

    @Nullable private String listeningPartyId;
    @Nullable private ChildEventListener membersListener;

    public PartyMemberRoster(
            @NonNull DatabaseReference partiesRef,
            @NonNull Consumer<String> errorSink,
            @NonNull Function<String, String> displayNameResolver) {
        this.partiesRef = partiesRef;
        this.errorSink = errorSink;
        this.displayNameResolver = displayNameResolver;
    }

    public void start(@NonNull String partyId) {
        stop();
        listeningPartyId = partyId;
        DatabaseReference membersRef = partiesRef.child(partyId).child("members");
        membersListener = new ChildEventListener() {
            @Override
            public void onChildAdded(@NonNull DataSnapshot snapshot, @Nullable String previousChildName) {
                String userId = snapshot.getKey();
                if (userId == null) return;
                String label = resolveLabel(userId, snapshot);
                memberUidToName.put(userId, label);
                publish();
            }

            @Override
            public void onChildChanged(@NonNull DataSnapshot snapshot, @Nullable String previousChildName) {
                String userId = snapshot.getKey();
                if (userId == null) return;
                try {
                    PartyFirebaseSessionModel session =
                            snapshot.getValue(PartyFirebaseSessionModel.class);
                    if (session != null && session.getDisplayName() != null
                            && !session.getDisplayName().trim().isEmpty()) {
                        memberUidToName.put(userId, session.getDisplayName().trim());
                        publish();
                    }
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onChildRemoved(@NonNull DataSnapshot snapshot) {
                String userId = snapshot.getKey();
                if (userId != null) {
                    memberUidToName.remove(userId);
                    publish();
                }
            }

            @Override
            public void onChildMoved(@NonNull DataSnapshot snapshot, @Nullable String previousChildName) {
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.e("PartyMemberRoster", "cancelled: " + error.getMessage());
                errorSink.accept("Failed to listen to party members: " + error.getMessage());
            }
        };
        membersRef.addChildEventListener(membersListener);
        PartyLog.d("PartyMemberRoster", "listening members party=" + partyId);
    }

    public void stop() {
        if (membersListener != null && listeningPartyId != null) {
            try {
                partiesRef.child(listeningPartyId).child("members")
                        .removeEventListener(membersListener);
            } catch (Exception e) {
                PartyLog.w("PartyMemberRoster", "stop listener failed", e);
            }
        }
        membersListener = null;
        listeningPartyId = null;
        memberUidToName.clear();
        guestNames.postValue(new ArrayList<>());
        guestCount.postValue(0);
    }

    @NonNull
    private String resolveLabel(@NonNull String userId, @NonNull DataSnapshot snapshot) {
        try {
            PartyFirebaseSessionModel session = snapshot.getValue(PartyFirebaseSessionModel.class);
            if (session != null && session.getDisplayName() != null
                    && !session.getDisplayName().trim().isEmpty()) {
                return session.getDisplayName().trim();
            }
        } catch (Exception ignored) {
        }
        try {
            String resolved = displayNameResolver.apply(userId);
            if (resolved != null && !resolved.trim().isEmpty()) return resolved.trim();
        } catch (Exception ignored) {
        }
        return "Guest " + userId.substring(0, Math.min(6, userId.length()));
    }

    private void publish() {
        List<String> names = new ArrayList<>(memberUidToName.values());
        guestNames.postValue(names);
        guestCount.postValue(names.size());
    }

    @Nullable
    public String findUidByDisplayName(@Nullable String name) {
        if (name == null || name.trim().isEmpty()) return null;
        String needle = name.trim();
        for (Map.Entry<String, String> e : memberUidToName.entrySet()) {
            if (needle.equalsIgnoreCase(e.getValue())) return e.getKey();
        }
        return null;
    }

    @NonNull
    public LiveData<List<String>> getGuestNames() {
        return guestNames;
    }

    @NonNull
    public LiveData<Integer> getGuestCount() {
        return guestCount;
    }

    public void clearUi() {
        memberUidToName.clear();
        guestNames.postValue(new ArrayList<>());
        guestCount.postValue(0);
    }

    /**
     * Optional one-shot users/{uid}/displayName read (best-effort).
     */
    @NonNull
    public static String fetchUserDisplayNameSync(@NonNull String uid) {
        try {
            // Best-effort blocking-style not available on main; return short id.
            // Callers may replace via async profile cache later.
            return "User " + uid.substring(0, Math.min(6, uid.length()));
        } catch (Exception e) {
            return "Guest";
        }
    }
}
