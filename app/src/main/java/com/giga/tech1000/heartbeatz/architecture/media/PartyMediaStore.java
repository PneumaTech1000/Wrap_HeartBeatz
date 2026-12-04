package com.giga.tech1000.heartbeatz.architecture.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Executor;

/**
 * Abstraction over party track object storage (Cloudflare R2 via presigned Worker).
 * Call from a background {@link Executor}; never block the main thread.
 */
public interface PartyMediaStore {

    @NonNull
    PartyMediaObject upload(
            @NonNull String partyId,
            @NonNull String trackId,
            @NonNull File file,
            @NonNull String mimeType,
            @Nullable String contentHash,
            @Nullable ProgressListener progress
    ) throws IOException;

    @NonNull
    PartyMediaObject upload(
            @NonNull String partyId,
            @NonNull String trackId,
            @NonNull InputStream data,
            @NonNull String mimeType,
            long contentLength,
            @Nullable String contentHash,
            @Nullable ProgressListener progress
    ) throws IOException;

    void delete(@NonNull String objectKey) throws IOException;

    void deletePartyPrefix(@NonNull String partyId) throws IOException;

    @NonNull
    default String resolvePlayableUrl(@NonNull PartyMediaObject object) throws IOException {
        return object.mediaUrl;
    }

    interface ProgressListener {
        void onProgress(float fraction01);
    }
}
