package com.giga.tech1000.heartbeatz.architecture.party;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;
import com.giga.tech1000.heartbeatz.architecture.di.AppContainer;
import com.giga.tech1000.heartbeatz.architecture.party.live.LiveLockState;
import com.giga.tech1000.heartbeatz.architecture.repositories.EnhancedFirebasePartyHostRepository;
import com.giga.tech1000.heartbeatz.architecture.repositories.PartyHostRepository;
import com.giga.tech1000.heartbeatz.architecture.repositories.PlaybackStateRepository;
import com.giga.tech1000.party_mode.core.PartyState;
import com.giga.tech1000.party_mode.model.PartyHost;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Party domain orchestration: state machine, discovery, host/guest session,
 * LiveBridge, Live Lock.
 * <p>
 * <b>Lifecycle:</b> Call {@link #dispose()} from the owning ViewModel's
 * {@code onCleared()}. Observers are stored and removed; delayed guest-start
 * callbacks are cancelled or ignored via {@link #sessionGeneration()}.
 * Does <b>not</b> release application-scoped Firebase repositories.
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

    private final AtomicBoolean disposed = new AtomicBoolean(false);
    private final AtomicBoolean observersBound = new AtomicBoolean(false);
    /** Bumped on leave / dispose / new join intent — invalidates delayed work. */
    private final AtomicInteger sessionGeneration = new AtomicInteger(0);
    @Nullable private Runnable pendingGuestStart;

    @Nullable private Observer<PartyHost> hostedPartyObserver;
    @Nullable private Observer<PartyHost> connectedHostObserver;
    @Nullable private Observer<Boolean> guestAuthObserver;
    @Nullable private Observer<Boolean> networkObserver;
    @Nullable private Observer<String> partyErrorObserver;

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
        if (disposed.get()) return;
        this.playback = repo;
    }

    /** Current session generation (for tests / diagnostics). */
    public int sessionGeneration() {
        return sessionGeneration.get();
    }

    public boolean isDisposed() {
        return disposed.get();
    }

    /**
     * Remove forever-observers, cancel delayed guest start, stop discovery/bridge.
     * Safe to call once; does not destroy {@link PartyHostRepository}.
     */
    public void dispose() {
        if (!disposed.compareAndSet(false, true)) return;
        PartyLog.d("PartyOrchestrator", "dispose gen=" + sessionGeneration.get());
        bumpSession();
        cancelPendingGuestStart();
        unbindRepositoryObservers();
        try {
            if (partyHost.isDiscoveringHosts()) {
                partyHost.stopDiscovery();
            }
        } catch (Exception e) {
            PartyLog.w("PartyOrchestrator", "stopDiscovery on dispose", e);
        }
        stopPartyBridge();
        disableLiveLock();
        partyState.postValue(PartyState.IDLE);
    }

    private void bumpSession() {
        sessionGeneration.incrementAndGet();
    }

    private void cancelPendingGuestStart() {
        Runnable r = pendingGuestStart;
        pendingGuestStart = null;
        if (r != null) {
            DomainThreads.removeCallbacks(r);
        }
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
        if (disposed.get()) return;
        PartyLog.d("PartyOrchestrator", "Starting party discovery");
        partyState.postValue(PartyState.SEARCHING);
        partyHost.startDiscovery();
    }

    public void stopDiscovery() {
        if (disposed.get()) return;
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
        if (disposed.get()) return;
        bumpSession();
        cancelPendingGuestStart();
        partyState.postValue(PartyState.CREATING);
        partyError.postValue(null);
        PartyLog.d("PartyOrchestrator", "Creating party: " + partyName);
        pendingPartyName = partyName;
        pendingPartyPin = pin;
        partyHost.createParty(partyName, pin);
    }

    public void joinParty(@Nullable PartyHost host, @NonNull String pin) {
        if (disposed.get()) return;
        if (host == null) {
            partyError.postValue("Host not available");
            return;
        }
        bumpSession();
        cancelPendingGuestStart();
        PartyLog.d("PartyOrchestrator", "Joining party: " + host.getPartyName());
        pendingPartyPin = pin;
        partyState.postValue(PartyState.CONNECTING);
        partyHost.joinParty(host, pin);
    }

    public void leaveParty() {
        if (disposed.get()) return;
        bumpSession();
        cancelPendingGuestStart();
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
        if (disposed.get()) return;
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
        if (disposed.get()) return;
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
            return new MutableLiveData<>(LiveLockState.IDLE);
        }
    }

    // ── bridge ────────────────────────────────────────────────────────────

    public void startHostBridge(@Nullable String partyId) {
        if (disposed.get() || partyId == null || partyId.isEmpty()) return;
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
        if (disposed.get() || partyId == null || partyId.isEmpty()) return;
        final int gen = sessionGeneration.get();
        try {
            PartyLiveBridge bridge = container().partyLiveBridge();
            PlaybackStateRepository repo;
            try {
                repo = requirePlayback();
            } catch (Exception e) {
                PartyLog.e("PartyOrchestrator", "startGuestBridge: playback not ready", e);
                cancelPendingGuestStart();
                final String pid = partyId;
                pendingGuestStart = () -> {
                    if (disposed.get() || sessionGeneration.get() != gen) {
                        PartyLog.d("PartyOrchestrator",
                                "guest start retry skipped (stale gen or disposed)");
                        return;
                    }
                    try {
                        PlaybackStateRepository retry = requirePlayback();
                        bridge.attachPlaybackForGuest(retry);
                        bridge.startGuest(pid);
                        PartyLog.i("PartyOrchestrator",
                                "startGuestBridge (retry) party=" + pid + " gen=" + gen);
                    } catch (Exception e2) {
                        PartyLog.e("PartyOrchestrator", "startGuestBridge retry failed", e2);
                        if (sessionGeneration.get() == gen && !disposed.get()) {
                            partyError.postValue("Playback not ready to join party");
                        }
                    }
                };
                DomainThreads.postOnMainDelayed(pendingGuestStart, 600);
                return;
            }
            if (sessionGeneration.get() != gen || disposed.get()) return;
            bridge.attachPlaybackForGuest(repo);
            bridge.startGuest(partyId);
            PartyLog.i("PartyOrchestrator", "startGuestBridge party=" + partyId + " gen=" + gen);
        } catch (Exception e) {
            PartyLog.e("PartyOrchestrator", "startGuestBridge failed", e);
        }
    }

    public void stopPartyBridge() {
        cancelPendingGuestStart();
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
        return new MutableLiveData<>(false);
    }

    // ── observers ─────────────────────────────────────────────────────────

    private void bindRepositoryObservers() {
        if (!observersBound.compareAndSet(false, true)) return;

        hostedPartyObserver = host -> {
            if (disposed.get()) return;
            if (host != null && partyHost.isHosting()) {
                PartyState cur = partyState.getValue();
                if (cur != PartyState.HOSTING) {
                    partyState.postValue(PartyState.HOSTING);
                    PartyLog.d("PartyOrchestrator",
                            "State → HOSTING (" + host.getPartyName() + ")");
                    pendingPartyName = host.getPartyName();
                    startHostBridge(host.getPartyId());
                } else {
                    pendingPartyName = host.getPartyName();
                }
            }
        };
        partyHost.getHostedParty().observeForever(hostedPartyObserver);

        connectedHostObserver = host -> {
            if (disposed.get()) return;
            if (host != null) {
                PartyState cur = partyState.getValue();
                if (cur == PartyState.CONNECTING
                        || cur == PartyState.SEARCHING
                        || cur == PartyState.FOUND) {
                    PartyLog.d("PartyOrchestrator",
                            "Connected host set while " + cur + " — waiting auth");
                }
            }
        };
        partyHost.getConnectedHost().observeForever(connectedHostObserver);

        guestAuthObserver = authenticated -> {
            if (disposed.get()) return;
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
        };
        partyHost.isGuestAuthenticated().observeForever(guestAuthObserver);

        if (partyHost instanceof EnhancedFirebasePartyHostRepository) {
            EnhancedFirebasePartyHostRepository enhanced =
                    (EnhancedFirebasePartyHostRepository) partyHost;
            networkObserver = isConnected -> {
                if (disposed.get()) return;
                if (!Boolean.TRUE.equals(isConnected) && isDiscovering()) {
                    stopDiscovery();
                    partyError.postValue("Lost network connection");
                }
            };
            enhanced.isNetworkConnected().observeForever(networkObserver);

            partyErrorObserver = error -> {
                if (disposed.get()) return;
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
            };
            enhanced.getPartyError().observeForever(partyErrorObserver);
        }
    }

    private void unbindRepositoryObservers() {
        if (!observersBound.getAndSet(false) && hostedPartyObserver == null) {
            return;
        }
        try {
            if (hostedPartyObserver != null) {
                partyHost.getHostedParty().removeObserver(hostedPartyObserver);
            }
            if (connectedHostObserver != null) {
                partyHost.getConnectedHost().removeObserver(connectedHostObserver);
            }
            if (guestAuthObserver != null) {
                partyHost.isGuestAuthenticated().removeObserver(guestAuthObserver);
            }
            if (partyHost instanceof EnhancedFirebasePartyHostRepository) {
                EnhancedFirebasePartyHostRepository enhanced =
                        (EnhancedFirebasePartyHostRepository) partyHost;
                if (networkObserver != null) {
                    enhanced.isNetworkConnected().removeObserver(networkObserver);
                }
                if (partyErrorObserver != null) {
                    enhanced.getPartyError().removeObserver(partyErrorObserver);
                }
            }
        } catch (Exception e) {
            PartyLog.w("PartyOrchestrator", "unbind observers", e);
        }
        hostedPartyObserver = null;
        connectedHostObserver = null;
        guestAuthObserver = null;
        networkObserver = null;
        partyErrorObserver = null;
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
