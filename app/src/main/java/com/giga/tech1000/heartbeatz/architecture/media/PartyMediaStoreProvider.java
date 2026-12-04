package com.giga.tech1000.heartbeatz.architecture.media;

import android.util.Log;

import androidx.annotation.NonNull;

/**
 * Factory: one place to switch Supabase ↔ R2 ↔ NoOp.
 */
public final class PartyMediaStoreProvider {

    private static final String TAG = "PartyMediaStoreProvider";

    private PartyMediaStoreProvider() {}

    @NonNull
    public static PartyMediaStore create(@NonNull PartyMediaConfig config) {
        switch (config.backend) {
            case SUPABASE:
                return new SupabasePartyMediaStore(config);
            case CLOUDFLARE_R2:
                if (!config.isConfigured()) {
                    Log.w(TAG, "R2 selected but presignApiBaseUrl not set — using NoOp");
                    return new NoOpPartyMediaStore();
                }
                return new R2PartyMediaStore(
                        config,
                        new HttpPresignedMediaAuth(config.presignApiBaseUrl));
            case NOOP:
            default:
                return new NoOpPartyMediaStore();
        }
    }
}
