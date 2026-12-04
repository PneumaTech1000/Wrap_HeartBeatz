package com.giga.tech1000.heartbeatz.architecture.media;

import android.util.Log;

import androidx.annotation.NonNull;

/**
 * Creates the active {@link PartyMediaStore} for party track storage.
 */
public final class PartyMediaStoreProvider {

    private static final String TAG = "PartyMediaStoreProvider";

    private PartyMediaStoreProvider() {}

    @NonNull
    public static PartyMediaStore create(@NonNull PartyMediaConfig config) {
        if (config.backend == PartyMediaConfig.Backend.NOOP || !config.isConfigured()) {
            if (config.backend != PartyMediaConfig.Backend.NOOP) {
                Log.w(TAG, "Party media not configured (missing https presignApiBaseUrl) — NoOp store");
            }
            return new NoOpPartyMediaStore();
        }
        return new R2PartyMediaStore(
                config,
                new HttpPresignedMediaAuth(config.presignApiBaseUrl));
    }
}
