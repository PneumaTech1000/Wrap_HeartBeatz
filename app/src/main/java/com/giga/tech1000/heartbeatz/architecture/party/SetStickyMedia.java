package com.giga.tech1000.heartbeatz.architecture.party;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Pure sticky media-URL rules for SET guest ingest.
 * Host heartbeats may omit {@code mediaUrl}; guests must not lose the track mid-play.
 */
public final class SetStickyMedia {

    private SetStickyMedia() {}

    /**
     * Result of applying sticky URL/objectKey onto an incoming sync packet fields.
     */
    public static final class Result {
        @Nullable public final String mediaUrl;
        @Nullable public final String objectKey;
        @Nullable public final String stickyUrl;
        @Nullable public final String stickyObjectKey;
        public final boolean hasPlayableUrl;

        public Result(
                @Nullable String mediaUrl,
                @Nullable String objectKey,
                @Nullable String stickyUrl,
                @Nullable String stickyObjectKey,
                boolean hasPlayableUrl) {
            this.mediaUrl = mediaUrl;
            this.objectKey = objectKey;
            this.stickyUrl = stickyUrl;
            this.stickyObjectKey = stickyObjectKey;
            this.hasPlayableUrl = hasPlayableUrl;
        }
    }

    /**
     * @param incomingUrl       packet mediaUrl (may be null/empty on heartbeat)
     * @param incomingObjectKey packet objectKey
     * @param lanUrl            optional venue LAN url (also counts as playable)
     * @param prevStickyUrl     last known good cloud/local url
     * @param prevStickyKey     last known object key
     */
    @NonNull
    public static Result apply(
            @Nullable String incomingUrl,
            @Nullable String incomingObjectKey,
            @Nullable String lanUrl,
            @Nullable String prevStickyUrl,
            @Nullable String prevStickyKey) {

        String stickyUrl = prevStickyUrl;
        String stickyKey = prevStickyKey;

        if (incomingUrl != null && !incomingUrl.isEmpty()) {
            stickyUrl = incomingUrl;
        }
        if (incomingObjectKey != null && !incomingObjectKey.isEmpty()) {
            stickyKey = incomingObjectKey;
        }

        String outUrl = incomingUrl;
        String outKey = incomingObjectKey;
        if ((outUrl == null || outUrl.isEmpty()) && stickyUrl != null && !stickyUrl.isEmpty()) {
            outUrl = stickyUrl;
            if (outKey == null || outKey.isEmpty()) {
                outKey = stickyKey;
            }
        }

        boolean hasUrl =
                (outUrl != null && !outUrl.isEmpty())
                        || (lanUrl != null && !lanUrl.isEmpty());

        return new Result(outUrl, outKey, stickyUrl, stickyKey, hasUrl);
    }

    /**
     * scheduleId must bump on track change / hard seek; heartbeats keep the same id.
     * Returns true if {@code next} should be treated as a new schedule vs {@code previous}.
     */
    public static boolean isNewSchedule(long previousScheduleId, long nextScheduleId) {
        if (nextScheduleId <= 0) return false;
        if (previousScheduleId <= 0) return true;
        return nextScheduleId != previousScheduleId;
    }
}
