package com.giga.tech1000.heartbeatz.architecture.media;

import android.util.Log;

import androidx.annotation.NonNull;

import com.giga.tech1000.heartbeatz.BuildConfig;

/**
 * Creates the active {@link PartyMediaStore} for party track storage.
 * <p>
 * Release builds fail closed when R2 presign is not configured — never silently
 * use {@link NoOpPartyMediaStore} in production (Phase 4).
 */
public final class PartyMediaStoreProvider {

    private static final String TAG = "PartyMediaStoreProvider";

    private PartyMediaStoreProvider() {}

    @NonNull
    public static PartyMediaStore create(@NonNull PartyMediaConfig config) {
        if (config.backend == PartyMediaConfig.Backend.NOOP) {
            if (!BuildConfig.DEBUG) {
                throw new IllegalStateException(
                        "PartyMediaConfig.Backend.NOOP is not allowed in release builds");
            }
            Log.w(TAG, "Using NoOp party media store (debug only)");
            return new NoOpPartyMediaStore();
        }

        if (!config.isConfigured()) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "Party media not configured — NoOp store (debug only). "
                        + "Set PRESIGN_API_BASE_URL for real uploads.");
                return new NoOpPartyMediaStore();
            }
            throw new IllegalStateException(
                    "Party media not configured for release. "
                            + "Set PRESIGN_API_BASE_URL to your Cloudflare Worker origin "
                            + "(https://…). NoOp fallback is disabled outside debug builds.");
        }

        return new R2PartyMediaStore(
                config,
                new HttpPresignedMediaAuth(config.presignApiBaseUrl));
    }
}
