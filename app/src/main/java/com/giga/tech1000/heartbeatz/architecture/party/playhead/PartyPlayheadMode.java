package com.giga.tech1000.heartbeatz.architecture.party.playhead;

/**
 * Which subsystem owns the audible timeline. See {@code PLAYHEAD_AUTHORITY.md}.
 */
public enum PartyPlayheadMode {

    /** No party — user / Media3 only. */
    SOLO,

    /**
     * Standard Party: host publishes SET; guest TimeEngine → TimeEnginePlayerBridge → Media3.
     * Default party mode.
     */
    STANDARD_SET,

    /**
     * Live Lock WebRTC is the audible source. SET must not seek/play Media3 on guests.
     * Metadata from SET may still update UI.
     */
    LIVE_LOCK
}
