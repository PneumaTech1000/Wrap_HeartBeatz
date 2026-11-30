package com.giga.tech1000.heartbeatz.architecture.party;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Immutable party/sync failure event for LiveData + logcat.
 */
public final class PartyFailure {

    public final long atMonoMs;
    @NonNull public final PartyFailureCode code;
    @NonNull public final String component;
    @NonNull public final String message;
    @Nullable public final String detail;
    /** Soft = diagnostic only; hard = may warrant UI toast. */
    public final boolean soft;

    public PartyFailure(
            long atMonoMs,
            @NonNull PartyFailureCode code,
            @NonNull String component,
            @NonNull String message,
            @Nullable String detail,
            boolean soft) {
        this.atMonoMs = atMonoMs;
        this.code = code;
        this.component = component;
        this.message = message;
        this.detail = detail;
        this.soft = soft;
    }

    @NonNull
    public String userMessage() {
        return message;
    }

    @NonNull
    @Override
    public String toString() {
        return code + " [" + component + "] " + message
                + (detail != null ? " | " + detail : "")
                + (soft ? " (soft)" : "");
    }
}
