package com.giga.tech1000.heartbeatz.architecture.repositories;

import android.content.Context;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.os.Build;
import android.util.Log;


import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyDiscoveryController;
import com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyFirebaseSessionModel;
import com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyLocalNetworkInfo;
import com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyMemberRoster;
import com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyNetworkMonitor;
import com.giga.tech1000.heartbeatz.utils.PartyIdUtil;
import com.giga.tech1000.heartbeatz.app_worker.HeartBeatzApp;

import com.google.firebase.BuildConfig;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.Query;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;
import com.giga.tech1000.party_mode.model.PartyHost;
import com.giga.tech1000.heartbeatz.architecture.party.PartyPresenceStore;
import com.giga.tech1000.heartbeatz.architecture.party.PartyFirebasePaths;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;
/**
 * Firebase-backed {@link PartyHostRepository} façade.
 * <p>
 * Collaborators (single-responsibility):
 * <ul>
 *   <li>{@link com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyNetworkMonitor}</li>
 *   <li>{@link com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyDiscoveryController}</li>
 *   <li>{@link com.giga.tech1000.heartbeatz.architecture.party.firebase.PartyMemberRoster}</li>
 *   <li>{@link com.giga.tech1000.heartbeatz.architecture.party.PartyPresenceStore}</li>
 * </ul>
 * Hosting/join/leave orchestration and party document listeners remain here.
 */
public class EnhancedFirebasePartyHostRepository extends FirebaseRepository implements PartyHostRepository {
    private static final String PARTIES_NODE = PartyFirebasePaths.PARTIES;
    private static final String PRESENCE_NODE = PartyFirebasePaths.PRESENCE;
    private final PartyPresenceStore presenceStore = new PartyPresenceStore();
    private static final String USERS_NODE = "users";

    // LiveData for UI observation (session orchestration)
    private final MutableLiveData<PartyHost> hostedPartyLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<PartyHost> connectedHostLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> guestAuthenticatedLiveData = new MutableLiveData<>(false);
    private final MutableLiveData<String> partyErrorLiveData = new MutableLiveData<>(null);

    // Collaborators
    private final PartyNetworkMonitor networkMonitor;
    private final PartyDiscoveryController discovery;
    private final PartyMemberRoster memberRoster;

    // Event listeners (session-scoped)
    private ValueEventListener hostedPartyEventListener;
    private ChildEventListener connectedGuestsEventListener;
    private ValueEventListener guestAuthenticatedEventListener;
    private ValueEventListener partyEventListener;
    private ValueEventListener presenceEventListener;

    // Current state tracking
    private String currentPartyId;
    private boolean isHosting = false;

    private final Context appContext;

    public EnhancedFirebasePartyHostRepository(Context context) {
        super(PARTIES_NODE);
        this.appContext = context.getApplicationContext();
        this.networkMonitor = new PartyNetworkMonitor(appContext);
        this.discovery = new PartyDiscoveryController(
                FirebaseDatabase.getInstance().getReference(
                        com.giga.tech1000.heartbeatz.architecture.party.PartyFirebasePaths.PARTY_DISCOVERY),
                this::validateAndEnhanceParty,
                msg -> partyErrorLiveData.postValue(msg));
        this.memberRoster = new PartyMemberRoster(
                databaseReference,
                msg -> partyErrorLiveData.postValue(msg),
                this::fetchUserDisplayNameSync);
        this.networkMonitor.addListener(connected -> {
            if (!connected) {
                PartyLog.w("EnhancedFirebasePartyHostRepository", "Network connection lost");
                if (discovery.isDiscovering()) {
                    discovery.stop();
                }
            } else {
                PartyLog.i("EnhancedFirebasePartyHostRepository", "Network connection restored");
            }
        });
        PartyLog.d("EnhancedFirebasePartyHostRepository", "initialized (network+discovery+roster collaborators)");
    }

    public void release() {
        // super.onCleared();
        networkMonitor.stop();
        // Clean up all listeners to prevent memory leaks
        stopDiscovery();
        stopListeningToMembers();
        cleanupPartyListener();
        stopPresenceListener();
        if (guestAuthenticatedEventListener != null) {
            if (currentPartyId != null) {
                DatabaseReference authRef = databaseReference.child(currentPartyId)
                        .child("authenticatedUsers")
                        .child(getCurrentUserId());
                authRef.removeEventListener(guestAuthenticatedEventListener);
            }
            guestAuthenticatedEventListener = null;
        }
        if (hostedPartyEventListener != null) {
            if (currentPartyId != null) {
                DatabaseReference partyRef = databaseReference.child(currentPartyId);
                partyRef.removeEventListener(hostedPartyEventListener);
            }
            hostedPartyEventListener = null;
        }
        if (connectedGuestsEventListener != null) {
            if (currentPartyId != null) {
                DatabaseReference guestsRef = databaseReference.child(currentPartyId)
                        .child("connectedGuests");
                guestsRef.removeEventListener(connectedGuestsEventListener);
            }
            connectedGuestsEventListener = null;
        }
    }

    // ============ NETWORK MONITORING (delegated) ============

    public interface NetworkChangeListener {
        void onNetworkChange(boolean isConnected);
    }

    public void addNetworkChangeListener(NetworkChangeListener listener) {
        if (listener == null) return;
        networkMonitor.addListener(listener::onNetworkChange);
    }

    public void removeNetworkChangeListener(NetworkChangeListener listener) {
        // PartyNetworkMonitor uses its own Listener type; removal by identity not critical for app lifecycle.
        // Prefer release() for full teardown.
    }

    @NonNull
    public LiveData<Boolean> isNetworkConnected() {
        return networkMonitor.getConnectedLiveData();
    }

    private boolean isNetworkConnectedFlag() {
        return networkMonitor.isConnected();
    }

    // ============ PARTY DISCOVERY (delegated) ============

    @Override
    public void startDiscovery() {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot start discovery: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }
        discovery.start();
    }

    @Override
    public void stopDiscovery() {
        discovery.stop();
    }

    private void startDiscoveryInternal() {
        startDiscovery();
    }

    private void stopDiscoveryInternal() {
        stopDiscovery();
    }

    private PartyHost validateAndEnhanceParty(PartyHost party, String snapshotKey) {
        if (party == null) {
            return null;
        }
        if (party.getPartyId() == null || party.getPartyId().isEmpty()) {
            party.setPartyId(snapshotKey);
        }
        if (party.getTimestamp() == 0) {
            party.setTimestamp(System.currentTimeMillis());
        }
        if (party.getIpAddress() == null || party.getIpAddress().isEmpty()) {
            party.setIpAddress(getLocalIpAddress());
        }
        if (party.getPort() <= 0) {
            party.setPort(getSecretPort());
        }
        if (party.getPartyName() == null) {
            party.setPartyName("Unnamed Party");
        }
        if (party.getOwnerId() == null) {
            party.setOwnerId("unknown");
        }
        return party;
    }

    @Override
    public boolean isDiscoveringHosts() {
        return discovery.isDiscovering();
    }

    @NonNull
    @Override
    public LiveData<List<PartyHost>> getDiscoveredHosts() {
        return discovery.getDiscoveredHosts();
    }

    // ============ PRESENCE AND AWARENESS FEATURES ============

    /**
     * Update user presence in the system
     * @param userId The user ID
     * @param isOnline Whether the user is online
     */
    public void updateUserPresence(String userId, boolean isOnline) {
        if (!networkMonitor.isConnected() || userId == null || userId.isEmpty()) {
            return;
        }
        presenceStore.setOnline(userId, isOnline, isAuthenticated()
                && userId.equals(getCurrentUserId()));
    }

    /**
     * Listen for presence updates from other users
     * @param listener Callback for presence updates
     */
    public void startPresenceListener(PresenceListener listener) {
        if (!networkMonitor.isConnected()) {
            return;
        }

        DatabaseReference presenceRef = FirebaseDatabase.getInstance()
                .getReference(PRESENCE_NODE);

        if (presenceEventListener != null) {
            presenceRef.removeEventListener(presenceEventListener);
        }

        presenceEventListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                for (DataSnapshot userSnapshot : snapshot.getChildren()) {
                    String userId = userSnapshot.getKey();
                    Boolean online = userSnapshot.child("online").getValue(Boolean.class);
                    Long lastSeen = userSnapshot.child("lastSeen").getValue(Long.class);

                    if (userId != null && online != null) {
                        listener.onPresenceUpdate(userId, online, lastSeen != null ? lastSeen : 0L);
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.e("EnhancedFirebasePartyHostRepository", "Presence listener cancelled: " + error.getMessage());
            }
        };

        presenceRef.addValueEventListener(presenceEventListener);
    }

    public void stopPresenceListener() {
        presenceStore.stopListening();
        presenceEventListener = null;
    }

    public interface PresenceListener {
        void onPresenceUpdate(String userId, boolean isOnline, long lastSeen);
    }

    // ============ HOST CREATION & MANAGEMENT (enhanced) ============

    @Override
    public void createParty(@NonNull String partyName, @NonNull String pin) {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot create party: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }

        // Check if user is authenticated
        if (!isAuthenticated()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot create party: user not authenticated");
            partyErrorLiveData.postValue("Please sign in to create a party");
            return;
        }

        PartyLog.d("EnhancedFirebasePartyHostRepository", "Creating party: " + partyName);

        // Validate inputs
        if (partyName == null || partyName.trim().isEmpty()) {
            partyErrorLiveData.postValue("Party name cannot be empty");
            return;
        }

        if (partyName.length() > 100) {
            partyErrorLiveData.postValue("Party name too long (max 100 characters)");
            return;
        }

        // Generate a new party ID
        String partyId = databaseReference.push().getKey();

        if (partyId == null) {
            PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to generate party ID");
            partyErrorLiveData.postValue("Failed to create party");
            return;
        }

        PartyHost host = new PartyHost();
        host.setPartyId(partyId);
        host.setPartyName(partyName.trim());
        host.setPin(pin);
        host.setOwnerId(getCurrentUserId());
        host.setIpAddress(getLocalIpAddress());
        host.setPort(getSecretPort());
        host.setTimestamp(System.currentTimeMillis());
        host.setPasswordProtected(!pin.isEmpty());

        // Party document without PIN; PIN lives under /party_secrets (owner-only read).
        java.util.Map<String, Object> partyMap = new java.util.HashMap<>();
        partyMap.put("partyId", host.getPartyId());
        partyMap.put("partyName", host.getPartyName());
        partyMap.put("ownerId", host.getOwnerId());
        partyMap.put("ipAddress", host.getIpAddress());
        partyMap.put("port", host.getPort());
        partyMap.put("timestamp", host.getTimestamp());
        partyMap.put("passwordProtected", host.isPasswordProtected());

        java.util.Map<String, Object> multi = new java.util.HashMap<>();
        multi.put("/parties/" + partyId, partyMap);
        if (pin != null && !pin.isEmpty()) {
            java.util.Map<String, Object> secret = new java.util.HashMap<>();
            secret.put("pin", pin);
            multi.put("/party_secrets/" + partyId, secret);
        }

        DatabaseReference partyRef = databaseReference.child(partyId);
        FirebaseDatabase.getInstance().getReference().updateChildren(multi)
                .addOnSuccessListener(aVoid -> {
                    PartyLog.d("EnhancedFirebasePartyHostRepository", "Party created successfully: " + partyId);
                    hostedPartyLiveData.postValue(host);
                    isHosting = true;
                    currentPartyId = partyId;

                    // Update presence
                    updateUserPresence(getCurrentUserId(), true);

                    // Register host in members (display name for roster)
                    String hostUid = getCurrentUserId();
                    if (hostUid != null) {
                        PartyFirebaseSessionModel hostSession = new PartyFirebaseSessionModel();
                        hostSession.setUserId(hostUid);
                        hostSession.setDisplayName(resolveDisplayName(hostUid));
                        hostSession.setJoinedAt(System.currentTimeMillis());
                        partyRef.child("members").child(hostUid).setValue(hostSession);
                    }

                    // Public discovery card (no pin / IP / port)
                    java.util.Map<String, Object> card = new java.util.HashMap<>();
                    card.put("partyId", partyId);
                    card.put("partyName", host.getPartyName());
                    card.put("ownerId", host.getOwnerId());
                    card.put("timestamp", host.getTimestamp());
                    card.put("passwordProtected", host.isPasswordProtected());
                    FirebaseDatabase.getInstance()
                            .getReference(com.giga.tech1000.heartbeatz.architecture.party.PartyFirebasePaths.PARTY_DISCOVERY)
                            .child(partyId)
                            .setValue(card)
                            .addOnFailureListener(e -> PartyLog.w(
                                    "EnhancedFirebasePartyHostRepository",
                                    "party_discovery publish failed: " + e.getMessage()));

                    // Start listening to members for this party
                    startListeningToMembers(partyId);
                    // Set up listener for the specific party to monitor changes
                    setupPartyListener(partyId);

                    // Clear any previous errors
                    partyErrorLiveData.postValue(null);
                })
                .addOnFailureListener(e -> {
                    PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to create party: " + e.getMessage());
                    partyErrorLiveData.postValue("Failed to create party: " + e.getMessage());
                });
    }

    @Override
    public void stopHosting() {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot stop hosting: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }

        if (!isHosting || currentPartyId == null) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Not currently hosting a party");
            partyErrorLiveData.postValue("Not hosting a party");
            return;
        }

        PartyLog.d("EnhancedFirebasePartyHostRepository", "Stopping hosting for party: " + currentPartyId);

        final String closingPartyId = currentPartyId;
        try {
            HeartBeatzApp.container(appContext).partyLiveBridge().onPartyClosed(closingPartyId);
        } catch (Exception e) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Party media purge schedule failed", e);
        }

        // Stop listening to members
        stopListeningToMembers();
        // Clean up party listener
        cleanupPartyListener();

        try {
            FirebaseDatabase.getInstance()
                    .getReference(com.giga.tech1000.heartbeatz.architecture.party.PartyFirebasePaths.PARTY_DISCOVERY)
                    .child(closingPartyId)
                    .removeValue();
        } catch (Exception e) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "party_discovery remove failed", e);
        }
        try {
            FirebaseDatabase.getInstance().getReference("party_secrets").child(closingPartyId).removeValue();
        } catch (Exception e) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "party_secrets remove failed", e);
        }

        DatabaseReference partyRef = databaseReference.child(closingPartyId);
        partyRef.removeValue()
                .addOnSuccessListener(aVoid -> {
                    PartyLog.d("EnhancedFirebasePartyHostRepository", "Party stopped successfully: " + closingPartyId);
                    hostedPartyLiveData.postValue(null);
                    connectedHostLiveData.postValue(null);
                    memberRoster.clearUi();
                    guestAuthenticatedLiveData.postValue(false);
                    isHosting = false;
                    currentPartyId = null;

                    // Update presence
                    updateUserPresence(getCurrentUserId(), false);
                })
                .addOnFailureListener(e -> {
                    PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to stop party: " + e.getMessage());
                    partyErrorLiveData.postValue("Failed to stop party: " + e.getMessage());
                });
    }

    @NonNull
    @Override
    public LiveData<PartyHost> getHostedParty() {
        return hostedPartyLiveData;
    }

    @NonNull
    @Override
    public LiveData<List<String>> getConnectedGuests() {
        return memberRoster.getGuestNames();
    }

    @NonNull
    @Override
    public LiveData<Integer> getGuestCount() {
        return memberRoster.getGuestCount();
    }

    // ============ GUEST CONNECTION (enhanced) ============

    @Override
    public void joinParty(@NonNull PartyHost host, @NonNull String pin) {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot join party: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }

        // Check if user is authenticated
        if (!isAuthenticated()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot join party: user not authenticated");
            partyErrorLiveData.postValue("Please sign in to join a party");
            return;
        }

        PartyLog.d("EnhancedFirebasePartyHostRepository", "Joining party: " + host.getPartyName() + " (ID: " + host.getPartyId() + ")");

        // Validate inputs
        if (host == null) {
            partyErrorLiveData.postValue("Invalid party information");
            return;
        }

        if (host.getPartyId() == null || host.getPartyId().isEmpty()) {
            partyErrorLiveData.postValue("Invalid party ID");
            return;
        }

        // Client-side PIN check only when discovery still carried a pin (legacy).
        // Secure path: discovery has no pin; RTDB rules validate joinPin on members write.
        if (host.getPin() != null && !host.getPin().isEmpty() && !host.validatePin(pin)) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Invalid PIN for party: " + host.getPartyName());
            guestAuthenticatedLiveData.postValue(false);
            partyErrorLiveData.postValue("Invalid PIN");
            return;
        }
        if (host.isPasswordProtected() && (pin == null || pin.isEmpty())) {
            partyErrorLiveData.postValue("PIN required");
            return;
        }

        currentPartyId = host.getPartyId();
        isHosting = false;

        // Guest connects TO this host — never mark as hosted party (that implies HOSTING)
        connectedHostLiveData.postValue(host);
        hostedPartyLiveData.postValue(null);

        // Mark as attempting to connect
        guestAuthenticatedLiveData.postValue(false);
        partyErrorLiveData.postValue(null);

        // PIN already validated: guest self-registers (no host-side auth gate required)
        DatabaseReference partyRef = databaseReference.child(currentPartyId);
        String currentUserId = getCurrentUserId();
        if (currentUserId == null) {
            partyErrorLiveData.postValue("Please sign in to join a party");
            return;
        }

        if (guestAuthenticatedEventListener != null) {
            DatabaseReference oldAuth = partyRef.child("authenticatedUsers").child(currentUserId);
            oldAuth.removeEventListener(guestAuthenticatedEventListener);
            guestAuthenticatedEventListener = null;
        }

        PartyFirebaseSessionModel session = createGuestSession(host);
        // Rules compare joinPin to parties/{id}/pin — required when passwordProtected
        session.setJoinPin(pin != null ? pin : "");

        // 1) Members first (establishes membership for subsequent reads/writes)
        partyRef.child("members").child(currentUserId).setValue(session)
                .addOnSuccessListener(aVoid -> {
                    PartyLog.d("EnhancedFirebasePartyHostRepository", "Joined party as member: " + host.getPartyName());
                    // 2) authenticatedUsers after membership exists
                    partyRef.child("authenticatedUsers").child(currentUserId).setValue(true)
                            .addOnFailureListener(e -> PartyLog.w(
                                    "EnhancedFirebasePartyHostRepository",
                                    "authenticatedUsers write: " + e.getMessage()));
                    guestAuthenticatedLiveData.postValue(true);
                    connectedHostLiveData.postValue(host);
                    startListeningToMembers(currentPartyId);
                    setupPartyListener(currentPartyId);
                    partyErrorLiveData.postValue(null);
                })
                .addOnFailureListener(e -> {
                    PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to join party as member", e);
                    guestAuthenticatedLiveData.postValue(false);
                    String msg = e.getMessage() != null ? e.getMessage() : "";
                    if (msg.contains("Permission") || msg.contains("permission")) {
                        partyErrorLiveData.postValue("Could not join — check PIN or party availability");
                    } else {
                        partyErrorLiveData.postValue("Failed to join party: " + msg);
                    }
                });
    }

    @NonNull
    private String resolveDisplayName(@Nullable String userId) {
        try {
            com.google.firebase.auth.FirebaseUser u = auth.getCurrentUser();
            if (u != null && u.getDisplayName() != null && !u.getDisplayName().trim().isEmpty()) {
                return u.getDisplayName().trim();
            }
            if (u != null && u.getEmail() != null && !u.getEmail().isEmpty()) {
                String e = u.getEmail();
                int at = e.indexOf('@');
                return at > 0 ? e.substring(0, at) : e;
            }
        } catch (Exception ignored) { }
        if (userId != null && userId.length() > 6) {
            return "Guest " + userId.substring(0, 6);
        }
        return "Guest";
    }

    private PartyFirebaseSessionModel createGuestSession(PartyHost host) {
        long joinTime = System.currentTimeMillis();
        String userId = getCurrentUserId();
        String partyToken = PartyIdUtil.encodePartyId(host.getPartyId(), userId);

        PartyFirebaseSessionModel session = new PartyFirebaseSessionModel();
        session.setUserId(userId);
        session.setPartyToken(partyToken);
        session.setJoinedAt(joinTime);
        session.setUserAgent("HeartBeatz/" + BuildConfig.VERSION_NAME);
        session.setDeviceModel(Build.MODEL);
        session.setOsVersion(String.valueOf(Build.VERSION.SDK_INT));
        session.setDisplayName(resolveDisplayName(userId));

        return session;
    }

    @Override
    public void leaveParty() {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot leave party: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }

        if (currentPartyId == null) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Not currently connected to a party");
            partyErrorLiveData.postValue("Not in a party");
            return;
        }

        // Prevent host from leaving without transferring host first
        if (isHosting) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Host must transfer host to a guest before leaving the party");
            partyErrorLiveData.postValue("Transfer host before leaving");
            return;
        }

        PartyLog.d("EnhancedFirebasePartyHostRepository", "Leaving party: " + currentPartyId);
        String userId = getCurrentUserId();

        if (userId == null) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot leave party: user not authenticated");
            partyErrorLiveData.postValue("Please sign in");
            return;
        }

        // Stop listening to members
        stopListeningToMembers();
        // Clean up party listener
        cleanupPartyListener();

        DatabaseReference partyRef = databaseReference.child(currentPartyId);

        if (userId != null) {
            partyRef.child("members").child(userId).removeValue();
            partyRef.child("authenticatedUsers").child(userId).removeValue()
                    .addOnSuccessListener(aVoid -> {
                        PartyLog.d("EnhancedFirebasePartyHostRepository", "Successfully left party");
                        updateUserPresence(userId, false);
                    })
                    .addOnFailureListener(e -> {
                        PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to leave party", e);
                        partyErrorLiveData.postValue("Failed to leave party: " + e.getMessage());
                    });
        }

        // Remove authentication listener
        if (guestAuthenticatedEventListener != null) {
            DatabaseReference authRef = partyRef.child("authenticatedUsers");
            if (authRef != null) {
                authRef.removeEventListener(guestAuthenticatedEventListener);
            }
            guestAuthenticatedEventListener = null;
        }

        // Reset state
        guestAuthenticatedLiveData.postValue(false);
        connectedHostLiveData.postValue(null);
        hostedPartyLiveData.postValue(null);
        currentPartyId = null;
        isHosting = false;
    }

    // ============ MEMBER & PARTY LISTENERS ============

    /**
     * Start listening to members of a specific party
     * @param partyId The ID of the party to listen to
     */
    private void startListeningToMembers(@NonNull String partyId) {
        memberRoster.start(partyId);
    }

    /**
     * Stop listening to members of the current party
     */
    private void stopListeningToMembers() {
        memberRoster.stop();
    }


    /**
     * Set up listener for the specific party to monitor changes (name, host, etc.)
     * @param partyId The ID of the party to listen to
     */
    private void setupPartyListener(@NonNull String partyId) {
        if (!networkMonitor.isConnected() || partyId == null) {
            return;
        }

        // Clean up any existing listener
        cleanupPartyListener();

        DatabaseReference partyRef = databaseReference.child(partyId);

        partyEventListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                // Party data has been updated (name, host, etc.)
                PartyHost updatedParty = snapshot.getValue(PartyHost.class);
                if (updatedParty != null) {
                    // Validate and enhance the party data
                    updatedParty = validateAndEnhanceParty(updatedParty, partyId);
                    if (updatedParty != null) {
                        // Update the hosted party info if we're hosting
                        if (isHosting && currentPartyId != null && currentPartyId.equals(partyId)) {
                            hostedPartyLiveData.postValue(updatedParty);
                        }
                        // Update the connected host info if we're a guest
                        else if (!isHosting && connectedHostLiveData.getValue() != null &&
                                connectedHostLiveData.getValue().getPartyId() != null &&
                                connectedHostLiveData.getValue().getPartyId().equals(partyId)) {
                            connectedHostLiveData.postValue(updatedParty);
                        }
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.e("EnhancedFirebasePartyHostRepository", "Party listener cancelled: " + error.getMessage());
                partyErrorLiveData.postValue("Failed to listen to party updates: " + error.getMessage());
            }
        };

        partyRef.addValueEventListener(partyEventListener);
        PartyLog.d("EnhancedFirebasePartyHostRepository", "Set up party listener for: " + partyId);
    }

    /**
     * Clean up the party listener
     */
    private void cleanupPartyListener() {
        if (partyEventListener != null && currentPartyId != null) {
            DatabaseReference partyRef = databaseReference.child(currentPartyId);
            partyRef.removeEventListener(partyEventListener);
            partyEventListener = null;
            PartyLog.d("EnhancedFirebasePartyHostRepository", "Cleaned up party listener for: " + currentPartyId);
        }
    }


    @NonNull
    private String fetchUserDisplayNameSync(@NonNull String uid) {
        return PartyMemberRoster.fetchUserDisplayNameSync(uid);
    }

    @Nullable
    public String findMemberUidByDisplayName(@Nullable String name) {
        return memberRoster.findUidByDisplayName(name);
    }


    // ============ HOST CONTROLS (enhanced) ============

    /**
     * Host-only method to kick a guest from the party
     * You must be the host of the party to call this method.
     *
     * @param userIdToKick The user ID of the guest to kick
     */
    public void kickGuest(String userIdToKick) {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot kick guest: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }

        if (!isHosting || currentPartyId == null) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot kick guest: not hosting or no active party");
            partyErrorLiveData.postValue("Not hosting a party");
            return;
        }

        // Verify we are the owner
        String ownerId = getOwnerId();
        if (ownerId == null || !ownerId.equals(getCurrentUserId())) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot kick guest: not the party owner");
            partyErrorLiveData.postValue("Only the host can kick guests");
            return;
        }

        // Validate the user to kick is actually a member
        DatabaseReference membersRef = databaseReference.child(currentPartyId)
                .child("members")
                .child(userIdToKick);

        membersRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    // User is a member, proceed with kick
                    PartyLog.d("EnhancedFirebasePartyHostRepository", "Host kicking user: " + userIdToKick);

                    // Remove the user from members
                    membersRef.removeValue()
                            .addOnSuccessListener(aVoid -> {
                                PartyLog.d("EnhancedFirebasePartyHostRepository", "Successfully kicked user: " + userIdToKick);
                                // Optionally send a real-time notification via WebRTC
                            })
                            .addOnFailureListener(e -> {
                                PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to kick user: " + e.getMessage());
                                partyErrorLiveData.postValue("Failed to kick user: " + e.getMessage());
                            });
                } else {
                    PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot kick guest: user is not a member of the party");
                    partyErrorLiveData.postValue("User is not in this party");
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to check membership for kicking: " + error.getMessage());
                partyErrorLiveData.postValue("Error checking membership: " + error.getMessage());
            }
        });
    }

    /**
     * Host-only method to transfer host role to a guest
     * You must be the current host to call this method.
     * After transfer, the original host becomes a guest in the party (if they don't leave).
     *
     * @param newHostUserId The user ID of the guest to transfer host role to
     */
    public void transferHost(String newHostUserId) {
        if (!networkMonitor.isConnected()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot transfer host: no network connection");
            partyErrorLiveData.postValue("No internet connection");
            return;
        }

        if (!isHosting || currentPartyId == null) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot transfer host: not hosting or no active party");
            partyErrorLiveData.postValue("Not hosting a party");
            return;
        }

        // Verify we are the owner
        String ownerId = getOwnerId();
        if (ownerId == null || !ownerId.equals(getCurrentUserId())) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot transfer host: not the party owner");
            partyErrorLiveData.postValue("Only the current host can transfer host");
            return;
        }

        if (newHostUserId == null || newHostUserId.isEmpty()) {
            PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot transfer host: invalid user ID");
            partyErrorLiveData.postValue("Invalid user ID");
            return;
        }

        // Verify the newHostUserId is a member of the party
        DatabaseReference membersRef = databaseReference.child(currentPartyId)
                .child("members")
                .child(newHostUserId);

        membersRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    // User is a member, proceed with transfer
                    PartyLog.d("EnhancedFirebasePartyHostRepository", "Host transferring host role to user: " + newHostUserId);

                    // Update the ownerId in Firebase
                    DatabaseReference partyRef = databaseReference.child(currentPartyId);
                    Map<String, Object> updates = new HashMap<>();
                    updates.put("ownerId", newHostUserId);
                    updates.put("timestamp", ServerValue.TIMESTAMP); // Update timestamp

                    partyRef.updateChildren(updates)
                            .addOnSuccessListener(aVoid -> {
                                PartyLog.d("EnhancedFirebasePartyHostRepository", "Host transferred to user: " + newHostUserId);
                                // Update local state: we are no longer the host
                                isHosting = false;
                                // Note: We remain in the party as a guest (if we don't leave)
                                // The hostedPartyLiveData will be updated via the partyEventListener
                                // when the ownerId change is propagated from Firebase.
                            })
                            .addOnFailureListener(e -> {
                                PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to transfer host: " + e.getMessage());
                                partyErrorLiveData.postValue("Failed to transfer host: " + e.getMessage());
                            });
                } else {
                    PartyLog.w("EnhancedFirebasePartyHostRepository", "Cannot transfer host: user is not a member of the party");
                    partyErrorLiveData.postValue("User is not in this party");
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to check membership for host transfer: " + error.getMessage());
                partyErrorLiveData.postValue("Error checking membership: " + error.getMessage());
            }
        });
    }

    @NonNull
    @Override
    public LiveData<PartyHost> getConnectedHost() {
        return connectedHostLiveData;
    }

    @NonNull
    @Override
    public LiveData<Boolean> isGuestAuthenticated() {
        return guestAuthenticatedLiveData;
    }

    // ============ ERROR HANDLING ============

    @NonNull
    public LiveData<String> getPartyError() {
        return partyErrorLiveData;
    }

    // ============ STATE CHECKS ============

    @Override
    public boolean isHosting() {
        return isHosting;
    }

    @Override
    public boolean isGuest() {
        // Guest = joined or joining a party we do not host
        return !isHosting && currentPartyId != null;
    }

    @Override
    public boolean isInPartyMode() {
        return isHosting() || isGuest();
    }

    // ============ HELPER METHODS ============

    /**
     * Secret port in the dynamic/private range, derived from the signed-in user id.
     * Uses {@link FirebaseRepository#getCurrentUserId()} (real Firebase Auth uid).
     */
    private int getSecretPort() {
        return PartyLocalNetworkInfo.secretPortForUser(getCurrentUserId());
    }

    private String getLocalIpAddress() {
        return PartyLocalNetworkInfo.resolveLocalIpAddress();
    }


    /**
     * Get the first IPv4 address found, or null if none
     * @return IPv4 address as string or null
     */
    @Nullable
    private String getIPv4Address() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();

                // Ignore loopback, virtual, and down interfaces
                if (iface.isLoopback() || !iface.isUp() ||
                        iface.getName().contains("vm") ||
                        iface.getName().contains("veth") ||
                        iface.getName().contains("docker") ||
                        iface.getName().contains("lo") ||
                        iface.getName().startsWith("br") ||
                        iface.getName().startsWith("vmnet")) {
                    continue;
                }

                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();

                    // Skip loopback addresses
                    if (addr.isLoopbackAddress()) {
                        continue;
                    }

                    // Return IPv4 addresses
                    if (addr instanceof Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            PartyLog.e("EnhancedFirebasePartyHostRepository", "Failed to get IPv4 address", e);
        }
        return null;
    }

    /**
     * Get the owner ID of the current party (if hosting)
     * @return Owner user ID or null if not hosting
     */
    private String getOwnerId() {
        PartyHost hostedParty = hostedPartyLiveData.getValue();
        if (hostedParty != null) {
            return hostedParty.getOwnerId();
        }
        return null;
    }

    /**
     * Check if the current user is the owner of the party they're hosting
     * @return true if the current user is the host and owner
     */
    public boolean isCurrentUserOwner() {
        if (!isHosting) {
            return false;
        }
        String currentUserId = getCurrentUserId();
        String ownerId = getOwnerId();
        return currentUserId != null && ownerId != null && currentUserId.equals(ownerId);
    }

    // ============ INTERFACE IMPLEMENTATIONS (delegating to parent) ============


    public List<String> getConnectedGuestsList() {
        List<String> v = memberRoster.getGuestNames().getValue();
        return v != null ? v : new ArrayList<>();
    }

    public int getGuestCountValue() {
        Integer v = memberRoster.getGuestCount().getValue();
        return v != null ? v : 0;
    }

    public PartyHost getHostedPartyValue() {
        return hostedPartyLiveData.getValue();
    }

    public PartyHost getConnectedHostValue() {
        return connectedHostLiveData.getValue();
    }

}
