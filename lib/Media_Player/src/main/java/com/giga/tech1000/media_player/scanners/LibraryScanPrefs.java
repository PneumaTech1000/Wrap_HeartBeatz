package com.giga.tech1000.media_player.scanners;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

/**
 * Library scan policy (min duration / ignore short clips).
 * Kept in SharedPreferences so the Media_Player module does not depend on app UI.
 */
public final class LibraryScanPrefs {

    private static final String PREFS = "hb_library_scan_v1";
    private static final String KEY_IGNORE_SHORT = "ignore_short";
    private static final String KEY_MIN_DURATION_MS = "min_duration_ms";

    /** Default threshold matching Settings "Ignore Short Audio (&lt;30s)". */
    public static final int DEFAULT_MIN_DURATION_MS = 30_000;

    private final SharedPreferences prefs;

    public LibraryScanPrefs(@NonNull Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean isIgnoreShortEnabled() {
        return prefs.getBoolean(KEY_IGNORE_SHORT, true);
    }

    public void setIgnoreShortEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_IGNORE_SHORT, enabled).apply();
    }

    public int getMinDurationMs() {
        int v = prefs.getInt(KEY_MIN_DURATION_MS, DEFAULT_MIN_DURATION_MS);
        return Math.max(0, v);
    }

    public void setMinDurationMs(int ms) {
        prefs.edit().putInt(KEY_MIN_DURATION_MS, Math.max(0, ms)).apply();
    }

    /**
     * Duration floor applied in MediaStore selection, or 0 when ignore-short is off.
     */
    public int effectiveMinDurationMs() {
        return isIgnoreShortEnabled() ? getMinDurationMs() : 0;
    }
}
