package com.giga.tech1000.heartbeatz.architecture.party;

import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;
import com.giga.tech1000.heartbeatz.architecture.di.AppContainer;
import com.giga.tech1000.heartbeatz.architecture.party.live.LiveLockManager;
import com.giga.tech1000.heartbeatz.architecture.party.live.LiveLockState;
import com.giga.tech1000.heartbeatz.architecture.repositories.EnhancedFirebasePartyHostRepository;
import com.giga.tech1000.heartbeatz.architecture.repositories.PlaybackStateRepository;
import com.giga.tech1000.heartbeatz.architecture.session.PartySession;
import com.giga.tech1000.party_mode.model.PartyHost;
import com.giga.tech1000.party_mode.core.PartyState;
import com.giga.tech1000.party_mode.repository.PartyHostRepository;

/**
 * Party domain orchestration: state machine, discovery, host/guest session, LiveBridge, Live Lock.
 * ViewModels expose {@link #getPartyState()} / errors and forward commands — they do not own this logic.
 */
public final class PartyOrchestrator {

    @NonNull private final Application app;
    @NonNull private final PartyHostRepository partyHost;
    @Nullable private PlaybackStateRepository playback;

    private final MutableLiveData<PartyState> partyState =
            new MutableLiveData<>(PartyState.IDLE);
    private final MutableLiveData<String> partyError =
            new MutableLiveData<>(null);

    private String pendingPartyName = "";
    private String pendingPartyPin = "";
    private boolean observersBound;

    public PartyOrchestrator(
            @NonNull Application application,
            @NonNull PartyHostRepository partyHost,
            @Nullable PlaybackStateRepository playback) {
        this.app = application;
        this.partyHost = partyHost;
        this.playback = playback;
        bindRepositoryObservers();
    }

    public void attachPlayback(@NonNull PlaybackStateRepository repo) {
        this.playback = repo;
    }

    @NonNull
    public LiveData<PartyState> getPartyState() {
        return partyState;
    }

    @NonNull
    public LiveData<String> getPartyError() {
        return partyError;
    }

    @Nullable
    public String getPendingPartyName() {
        return pendingPartyName;
    }

    @Nullable
    public String getPendingPartyPin() {
        return pendingPartyPin;
    }

    @NonNull
    public PartyHostRepository hostRepository() {
        return partyHost;
    }

    // ── commands ──────────────────────────────────────────────────────────

    public void startDiscovery() {
        PartyLog.d("PartyOrchestrator", "Starting party discovery");
        partyState.postValue(PartyState.SEARCHING);
        partyHost.startDiscovery();
    }

    public void stopDiscovery() {
        PartyLog.d("PartyOrchestrator", "Stopping party discovery");
        PartyState cur = partyState.getValue();
        if (cur == PartyState.SEARCHING
                || cur == PartyState.FOUND
                || cur == PartyState.CONNECTING) {
            partyState.postValue(PartyState.IDLE);
        }
        partyHost.stopDiscovery();
    }

    public void createParty(@NonNull String partyName, @NonNull String pin) {
        partyState.postValue(PartyState.CREATING);
        partyError.postValue(null);
        PartyLog.d("PartyOrchestrator", "Creating party: " + partyName);
        pendingPartyName = partyName;
        pendingPartyPin = pin;
        partyHost.createParty(partyName, pin);
    }

    public void joinParty(@Nullable PartyHost host, @NonNull String pin) {
        if (host == null) {
            partyError.postValue("Host not available");
            return;
        }
        PartyLog.d("PartyOrchestrator", "Joining party: " + host.getPartyName());
        pendingPartyPin = pin;
        partyState.postValue(PartyState.CONNECTING);
        partyHost.joinParty(host, pin);
    }

    public void leaveParty() {
        disableLiveLock();
        PartyLog.d("PartyOrchestrator", "Leaving party (hosting=" + partyHost.isHosting()
                + " guest=" + partyHost.isGuest() + ")");
        partyError.postValue(null);
        stopPartyBridge();
        try {
            partyHost.stopDiscovery();
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.UNKNOWN,
                    "PartyOrchestrator", "stopDiscovery on leave", e);
        }
        if (partyHost.isHosting()) {
            partyHost.stopHosting();
        } else if (partyHost.isGuest()) {
            partyHost.leaveParty();
        }
        partyState.postValue(PartyState.IDLE);
    }

    // ── Live Lock ─────────────────────────────────────────────────────────

    public void enableLiveLock() {
        if (!partyHost.isHosting()) {
            PartyLog.w("PartyOrchestrator", "enableLiveLock: not hosting");
            return;
        }
        try {
            PartyHost hosted = partyHost.getHostedParty().getValue();
            if (hosted == null || hosted.getPartyId() == null) return;
            container().liveLockManager().startAsHost(hosted.getPartyId());
        } catch (Exception e) {
            PartyLog.e("PartyOrchestrator", "enableLiveLock failed", e);
            PartyFailureReporter.get().soft(PartyFailureCode.LIVE_LOCK,
                    "PartyOrchestrator", "enableLiveLock", e);
        }
    }

    public void attachLiveLockAsGuest() {
        try {
            PartyHost ch = partyHost.getConnectedHost().getValue();
            if (ch == null || ch.getPartyId() == null) return;
            container().liveLockManager().startAsGuest(ch.getPartyId());
        } catch (Exception e) {
            PartyLog.e("PartyOrchestrator", "attachLiveLockAsGuest failed", e);
        }
    }

    public void disableLiveLock() {
        try {
            container().liveLockManager().stop();
        } catch (Exception e) {
            PartyLog.w("PartyOrchestrator", "disableLiveLock: " + e.getMessage());
        }
    }

    @NonNull
    public LiveData<LiveLockState> getLiveLockState() {
        try {
            return container().liveLockManager().getState();
        } catch (Exception e) {
            MutableLiveData<LiveLockState> idle = new MutableLiveData<>(LiveLockState.IDLE);
            return idle;
        }
    }

    // ── bridge ────────────────────────────────────────────────────────────

    public void startHostBridge(@Nullable String partyId) {
        if (partyId == null || partyId.isEmpty()) return;
        try {
            PartyLiveBridge bridge = container().partyLiveBridge();
            PlaybackStateRepository repo = requirePlayback();
            bridge.startHost(partyId, repo);
        } catch (Exception e) {
            PartyLog.e("PartyOrchestrator", "startHostBridge failed", e);
            partyError.postValue("Could not start host playback bridge");
        }
    }

    public void startGuestBridge(@Nullable String partyId) {
        if (partyId == null || partyId.isEmpty()) return;
        try {
            PartyLiveBridge bridge = container().partyLiveBridge();
            PlaybackStateRepository repo;
            try {
                repo = requirePlayback();
            } catch (Exception e) {
                PartyLog.e("PartyOrchestrator", "startGuestBridge: playback not ready", e);
                DomainThreads.postOnMainDelayed(() -> {
                    try {
                        PlaybackStateRepository retry = requirePlayback();
                        bridge.attachPlaybackForGuest(retry);
                        bridge.startGuest(partyId);
                    } catch (Exception e2) {
                        PartyLog.e("PartyOrchestrator", "startGuestBridge retry failed", e2);
                        partyError.postValue("Playback not ready to join party");
                    }
                }, 600);
                return;
            }
            bridge.attachPlaybackForGuest(repo);
            bridge.startGuest(partyId);
            PartyLog.i("PartyOrchestrator", "startGuestBridge party=" + partyId);
        } catch (Exception e) {
            PartyLog.e("PartyOrchestrator", "startGuestBridge failed", e);
        }
    }

    public void stopPartyBridge() {
        try {
            container().partyLiveBridge().stopAll();
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.UNKNOWN,
                    "PartyOrchestrator", "stopPartyBridge", e);
        }
    }

    @NonNull
    public LiveData<PartyPlaybackSync> getPartyPlaybackSync() {
        return container().partyLiveBridge().getLatestSync();
    }

    @NonNull
    public LiveData<Boolean> isGuestPlayerLocked() {
        return container().partyLiveBridge().getGuestLockedUi();
    }

    @NonNull
    public LiveData<Boolean> getGuestReadyForUi() {
        return container().partyLiveBridge().getGuestReadyForUi();
    }

    // ── queries ───────────────────────────────────────────────────────────

    public boolean isHosting() {
        return partyHost.isHosting();
    }

    public boolean isGuest() {
        return partyHost.isGuest();
    }

    public boolean isInPartyMode() {
        return partyHost.isInPartyMode();
    }

    public boolean isDiscovering() {
        return partyHost.isDiscoveringHosts();
    }

    public boolean isNetworkConnected() {
        if (partyHost instanceof EnhancedFirebasePartyHostRepository) {
            Boolean c = ((EnhancedFirebasePartyHostRepository) partyHost)
                    .isNetworkConnected().getValue();
            return c != null && c;
        }
        return false;
    }

    @NonNull
    public LiveData<Boolean> getNetworkConnectivity() {
        if (partyHost instanceof EnhancedFirebasePartyHostRepository) {
            return ((EnhancedFirebasePartyHostRepository) partyHost).isNetworkConnected();
        }
        MutableLiveData<Boolean> d = new MutableLiveData<>(false);
        return d;
    }

    // ── internal ──────────────────────────────────────────────────────────

    private void bindRepositoryObservers() {
        if (observersBound) return;
        observersBound = true;

        partyHost.getHostedParty().observeForever(host -> {
            if (host != null && partyHost.isHosting()) {
                PartyState cur = partyState.getValue();
                if (cur != PartyState.HOSTING) {
                    partyState.postValue(PartyState.HOSTING);
                    PartyLog.d("PartyOrchestrator", "State → HOSTING (" + host.getPartyName() + ")");
                    pendingPartyName = host.getPartyName();
                    startHostBridge(host.getPartyId());
                } else {
                    pendingPartyName = host.getPartyName();
                }
            }
        });

        partyHost.getConnectedHost().observeForever(host -> {
            if (host != null) {
                PartyState cur = partyState.getValue();
                if (cur == PartyState.CONNECTING
                        || cur == PartyState.SEARCHING
                        || cur == PartyState.FOUND) {
                    PartyLog.d("PartyOrchestrator",
                            "Connected host set while " + cur + " — waiting auth");
                }
            }
        });

        partyHost.isGuestAuthenticated().observeForever(authenticated -> {
            if (Boolean.TRUE.equals(authenticated) && !partyHost.isHosting()) {
                partyState.postValue(PartyState.JOINED);
                PartyLog.d("PartyOrchestrator", "State → JOINED");
                PartyHost ch = partyHost.getConnectedHost().getValue();
                if (ch != null && ch.getPartyId() != null) {
                    startGuestBridge(ch.getPartyId());
                    attachLiveLockAsGuest();
                }
            } else if (!Boolean.TRUE.equals(authenticated) && !partyHost.isHosting()) {
                stopPartyBridge();
            }
        });

        if (partyHost instanceof EnhancedFirebasePartyHostRepository) {
            EnhancedFirebasePartyHostRepository enhanced =
                    (EnhancedFirebasePartyHostRepository) partyHost;
            enhanced.isNetworkConnected().observeForever(isConnected -> {
                if (!Boolean.TRUE.equals(isConnected) && isDiscovering()) {
                    stopDiscovery();
                    partyError.postValue("Lost network connection");
                }
            });
            enhanced.getPartyError().observeForever(error -> {
                if (error != null && !error.isEmpty()) {
                    partyError.postValue(error);
                    PartyLog.e("PartyOrchestrator", "Party error: " + error);
                    PartyState cur = partyState.getValue();
                    if (cur == PartyState.CONNECTING
                            || cur == PartyState.SEARCHING
                            || cur == PartyState.FOUND
                            || cur == PartyState.CREATING) {
                        try {
                            partyHost.stopDiscovery();
                        } catch (Exception ignored) { }
                        partyState.postValue(PartyState.IDLE);
                    }
                }
            });
        }
    }

    @NonNull
    private PlaybackStateRepository requirePlayback() {
        if (playback == null) {
            throw new IllegalStateException(
                    "PlaybackStateRepository not ready — attach after UIThread.init()");
        }
        return playback;
    }

    @NonNull
    private AppContainer container() {
        return com.giga.tech1000.heartbeatz.app_worker.HeartBeatzApp.container(app);
    }
}
