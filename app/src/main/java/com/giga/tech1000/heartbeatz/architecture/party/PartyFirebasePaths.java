package com.giga.tech1000.heartbeatz.architecture.party;

/**
 * Single place for Realtime Database path segments used by party mode.
 */
public final class PartyFirebasePaths {
    public static final String PARTIES = "parties";
    /** Public listing only — no pin, IP, or port. */
    public static final String PARTY_DISCOVERY = "party_discovery";
    public static final String PRESENCE = "presence";
    public static final String USERS = "users";
    public static final String MEMBERS = "members";
    public static final String AUTHENTICATED_USERS = "authenticatedUsers";
    public static final String WEBRTC_SIGNALING = "webrtc_signaling";
    public static final String SYNC = "sync";
    public static final String QUEUE = "queue";
    public static final String VENUE = "venue";
    public static final String LIVE_LOCK = "live_lock";

    private PartyFirebasePaths() {}
}
