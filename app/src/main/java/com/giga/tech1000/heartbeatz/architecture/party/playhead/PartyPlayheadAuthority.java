package com.giga.tech1000.heartbeatz.architecture.party.playhead;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;

/**
 * Process-wide gate for party playhead commands.
 * <p>
 * <b>Single pipeline (Standard):</b>
 * host publish → {@code parties/{id}/sync} → TimeEngine → TimeEnginePlayerBridge → Media3.
 * <p>
 * Venue resolves URLs only. Live Lock replaces Media3 as the audible source and
 * must flip mode to {@link PartyPlayheadMode#LIVE_LOCK} so SET does not seek.
 * <p>
 * Thread-safe; call from main or background (atomic mode + logging).
 */
public final class PartyPlayheadAuthority {

    private static final PartyPlayheadAuthority INSTANCE = new PartyPlayheadAuthority();

    private final Object lock = new Object();
    private volatile PartyPlayheadMode mode = PartyPlayheadMode.SOLO;
    private volatile boolean hosting;
    @Nullable private volatile String partyId;

    private final MutableLiveData<PartyPlayheadMode> modeLive =
            new MutableLiveData<>(PartyPlayheadMode.SOLO);

    private PartyPlayheadAuthority() {}

    @NonNull
    public static PartyPlayheadAuthority get() {
        return INSTANCE;
    }

    @NonNull
    public PartyPlayheadMode mode() {
        return mode;
    }

    @NonNull
    public LiveData<PartyPlayheadMode> observeMode() {
        return modeLive;
    }

    public boolean isHosting() {
        return hosting;
    }

    @Nullable
    public String partyId() {
        return partyId;
    }

    /** Host or guest entered Standard Party. */
    public void enterStandardParty(@NonNull String partyId, boolean asHost) {
        synchronized (lock) {
            this.partyId = partyId;
            this.hosting = asHost;
            setModeLocked(PartyPlayheadMode.STANDARD_SET, "enterStandard party=" + partyId
                    + " host=" + asHost);
        }
    }

    /** Live Lock audio became authoritative for this party. */
    public void enterLiveLock(@NonNull String partyId) {
        synchronized (lock) {
            this.partyId = partyId;
            setModeLocked(PartyPlayheadMode.LIVE_LOCK, "enterLiveLock party=" + partyId);
        }
    }

    /** Live Lock ended; restore SET if still in a party. */
    public void exitLiveLock() {
        synchronized (lock) {
            if (mode != PartyPlayheadMode.LIVE_LOCK) return;
            if (partyId != null) {
                setModeLocked(PartyPlayheadMode.STANDARD_SET, "exitLiveLock → STANDARD_SET");
            } else {
                setModeLocked(PartyPlayheadMode.SOLO, "exitLiveLock → SOLO");
            }
        }
    }

    /** Party closed or left. */
    public void clearParty() {
        synchronized (lock) {
            this.partyId = null;
            this.hosting = false;
            setModeLocked(PartyPlayheadMode.SOLO, "clearParty");
        }
    }

    /**
     * Guest Media3 transport (seek / play / pause / rate) for SET sync is allowed
     * only in {@link PartyPlayheadMode#STANDARD_SET} and only for non-host.
     */
    public boolean allowsGuestSetMedia3Transport() {
        return mode == PartyPlayheadMode.STANDARD_SET && !hosting;
    }

    /**
     * Host may publish SET packets whenever in STANDARD_SET (or LIVE_LOCK for metadata).
     */
    public boolean allowsHostSetPublish() {
        return hosting && partyId != null
                && (mode == PartyPlayheadMode.STANDARD_SET || mode == PartyPlayheadMode.LIVE_LOCK);
    }

    /**
     * Whether guests should treat WebRTC as audible truth.
     */
    public boolean isLiveLockAudioAuthoritative() {
        return mode == PartyPlayheadMode.LIVE_LOCK;
    }

    private void setModeLocked(@NonNull PartyPlayheadMode next, @NonNull String reason) {
        PartyPlayheadMode prev = this.mode;
        if (prev == next) return;
        this.mode = next;
        modeLive.postValue(next);
        PartyLog.i("PlayheadAuthority", prev + " → " + next + " (" + reason + ")");
    }
}
