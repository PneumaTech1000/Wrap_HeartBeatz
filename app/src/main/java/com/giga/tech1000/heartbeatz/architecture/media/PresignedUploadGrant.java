package com.giga.tech1000.heartbeatz.architecture.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Short-lived authorization for a single object operation.
 * Issued by a trusted backend — the Android client never holds R2 secret keys.
 */
public final class PresignedUploadGrant {

    @NonNull public final String objectKey;
    /** HTTPS PUT (or POST) URL for the upload body. */
    @NonNull public final String uploadUrl;
    /** Optional playable GET URL (may be CDN public or presigned). */
    @Nullable public final String playableUrl;
    /** Optional DELETE URL for this object. */
    @Nullable public final String deleteUrl;
    /** Epoch millis when uploadUrl expires; 0 if unknown. */
    public final long expiresAtEpochMs;

    public PresignedUploadGrant(
            @NonNull String objectKey,
            @NonNull String uploadUrl,
            @Nullable String playableUrl,
            @Nullable String deleteUrl,
            long expiresAtEpochMs) {
        this.objectKey = objectKey;
        this.uploadUrl = uploadUrl;
        this.playableUrl = playableUrl;
        this.deleteUrl = deleteUrl;
        this.expiresAtEpochMs = expiresAtEpochMs;
    }

    public boolean isExpired(long nowEpochMs) {
        return expiresAtEpochMs > 0 && nowEpochMs >= expiresAtEpochMs;
    }
}
