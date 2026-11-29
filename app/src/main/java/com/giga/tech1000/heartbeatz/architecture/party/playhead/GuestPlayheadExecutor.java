package com.giga.tech1000.heartbeatz.architecture.party.playhead;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.giga.tech1000.heartbeatz.architecture.repositories.PlaybackStateRepository;
import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeAnchor;

/**
 * Sole interface for guest SET → Media3 transport.
 * Implementations must consult {@link PartyPlayheadAuthority#allowsGuestSetMedia3Transport()}
 * before seek/play/pause/rate.
 */
public interface GuestPlayheadExecutor {

    void bindPlayback(@Nullable PlaybackStateRepository playback);

    void unbindPlayback();

    /** Apply a schedule anchor from the host SET document. */
    void onAnchor(@NonNull TimeAnchor anchor);

    void stop();
}
