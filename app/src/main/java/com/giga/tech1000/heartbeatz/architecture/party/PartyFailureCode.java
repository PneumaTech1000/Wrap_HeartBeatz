package com.giga.tech1000.heartbeatz.architecture.party;

/**
 * Typed party/sync failure codes for diagnostics and optional UI.
 * Prefer these over silent {@code catch (Exception ignored)}.
 */
public enum PartyFailureCode {

    /** Firebase RTDB observe/write failed. */
    SYNC_IO,

    /** Host publish of SET packet failed. */
    SET_PUBLISH,

    /** Cloud / R2 / Supabase upload failed. */
    MEDIA_UPLOAD,

    /** Cloud object delete / purge failed. */
    MEDIA_PURGE,

    /** Media3 seek/play/pause during SET sync failed. */
    PLAYBACK_TRANSPORT,

    /** Guest could not load/buffer the party media URL. */
    PLAYBACK_LOAD,

    /** TimeEngine / bridge internal fault. */
    TIME_ENGINE,

    /** Venue LAN server or probe fault. */
    VENUE,

    /** Live Lock / WebRTC fault. */
    LIVE_LOCK,

    /** Unexpected; still logged and surfaced. */
    UNKNOWN
}
