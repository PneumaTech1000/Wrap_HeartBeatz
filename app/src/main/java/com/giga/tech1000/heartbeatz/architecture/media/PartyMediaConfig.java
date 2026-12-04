package com.giga.tech1000.heartbeatz.architecture.media;

import androidx.annotation.NonNull;

/**
 * Party track object storage configuration.
 * Production uses Cloudflare R2 via a Worker that mints presigned URLs
 * ({@link #presignApiBaseUrl}). The app never holds R2 secret keys.
 */
public final class PartyMediaConfig {

    public enum Backend {
        CLOUDFLARE_R2,
        NOOP
    }

    @NonNull
    public Backend backend = Backend.CLOUDFLARE_R2;

    /**
     * Deployed Worker origin, no trailing slash.
     * Example: {@code https://heartbeatz-party-media.your-subdomain.workers.dev}
     */
    @NonNull
    public String presignApiBaseUrl = "";

    /**
     * Optional public CDN base for playable URLs when the Worker returns
     * non-presigned public object URLs. Usually left empty (Worker returns GET grants).
     */
    @NonNull
    public String r2PublicBaseUrl = "";

    /** Hint only; enforcement is server-side on the Worker. */
    public long signedUrlTtlSeconds = 3600;

    @NonNull
    public static PartyMediaConfig production(@NonNull String presignApiBaseUrl) {
        PartyMediaConfig c = new PartyMediaConfig();
        c.backend = Backend.CLOUDFLARE_R2;
        c.presignApiBaseUrl = trimSlash(presignApiBaseUrl);
        return c;
    }

    @NonNull
    public static PartyMediaConfig fromBuildConfig(
            @NonNull String presignApiBaseUrl,
            boolean allowNoopWhenEmpty) {
        String base = trimSlash(presignApiBaseUrl == null ? "" : presignApiBaseUrl);
        if (base.isEmpty()) {
            if (allowNoopWhenEmpty) {
                PartyMediaConfig c = new PartyMediaConfig();
                c.backend = Backend.NOOP;
                return c;
            }
            PartyMediaConfig c = new PartyMediaConfig();
            c.backend = Backend.CLOUDFLARE_R2;
            c.presignApiBaseUrl = "";
            return c;
        }
        return production(base);
    }

    public boolean isConfigured() {
        if (backend == Backend.NOOP) return true;
        return presignApiBaseUrl != null
                && !presignApiBaseUrl.isEmpty()
                && presignApiBaseUrl.startsWith("https://");
    }

    @NonNull
    private static String trimSlash(@NonNull String s) {
        if (s.endsWith("/")) {
            return s.substring(0, s.length() - 1);
        }
        return s;
    }
}
