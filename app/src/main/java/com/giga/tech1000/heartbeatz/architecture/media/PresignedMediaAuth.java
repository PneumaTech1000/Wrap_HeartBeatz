package com.giga.tech1000.heartbeatz.architecture.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;

/**
 * Issues short-lived storage credentials for party media.
 * Production path: HTTPS API that verifies Firebase Auth and returns R2 presigned URLs.
 * The mobile app must never embed Cloudflare R2 secret access keys.
 */
public interface PresignedMediaAuth {

    /**
     * Request permission to upload a party track object.
     *
     * @param partyId       Firebase party id (membership must be verified server-side)
     * @param trackId       logical track id
     * @param objectKeyHint preferred object key layout (server may rewrite)
     * @param mimeType      content type
     * @param contentLength size in bytes when known; -1 if unknown
     * @param idToken       Firebase ID token for the signed-in user
     */
    @NonNull
    PresignedUploadGrant requestUpload(
            @NonNull String partyId,
            @NonNull String trackId,
            @NonNull String objectKeyHint,
            @NonNull String mimeType,
            long contentLength,
            @NonNull String idToken
    ) throws IOException;

    /**
     * Request a playable URL for an existing object (refresh expired GETs).
     */
    @NonNull
    String requestPlayableUrl(
            @NonNull String objectKey,
            @NonNull String idToken
    ) throws IOException;

    /**
     * Request authorization to delete one object (host / lifecycle).
     *
     * @return DELETE URL, or null if the backend performs the delete itself and already did
     */
    @Nullable
    String requestDeleteUrl(
            @NonNull String objectKey,
            @NonNull String idToken
    ) throws IOException;

    /**
     * Ask the backend to purge an entire party prefix (preferred over client list+delete).
     *
     * @return number of objects the backend reported deleted, or -1 if unknown
     */
    int requestDeletePartyPrefix(
            @NonNull String partyId,
            @NonNull String idToken
    ) throws IOException;
}
