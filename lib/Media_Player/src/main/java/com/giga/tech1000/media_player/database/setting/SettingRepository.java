package com.giga.tech1000.media_player.database.setting;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.giga.tech1000.media_player.database.SettingDao;
import com.giga.tech1000.media_player.interfaces.SettingMutator;
import com.giga.tech1000.media_player.models.extended_models.SettingEntity;
import com.giga.tech1000.media_player.utils.enums.ThemeMode;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Durable app settings: Room is source of truth; SharedPreferences mirrors hot keys
 * (theme, toggles) for synchronous restore before the first Activity draws.
 */
public final class SettingRepository {

    private static final String TAG = "SettingRepository";
    private static final String PREFS = "hb_user_settings";
    private static final String KEY_THEME = "theme_mode";
    private static final String KEY_KEEP_SCREEN = "keep_screen_on";
    private static final String KEY_SHOW_LYRICS = "show_lyrics";
    private static final String KEY_GAPLESS = "gapless";
    private static final String KEY_CROSSFADE_MS = "crossfade_ms";
    private static final String KEY_AUTO_PAUSE = "auto_pause";
    private static final String KEY_RESUME_RECONNECT = "resume_reconnect";
    private static final String KEY_LOCK_SCREEN = "lock_screen";
    private static final String KEY_REPLAY_GAIN = "replay_gain";

    private static volatile SettingRepository INSTANCE;

    private final SettingDao dao;
    private final ExecutorService executor;
    private final SharedPreferences prefs;
    private final CountDownLatch ready = new CountDownLatch(1);

    private volatile SettingEntity cached;

    public SettingRepository(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Context cannot be null");
        }
        Context app = context.getApplicationContext();
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SettingDatabase db = SettingDatabase.getInstance(app);
        dao = db.settingDao();
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "settings-io");
            t.setDaemon(true);
            return t;
        });

        // Phase 5: deterministic bootstrap order —
        // 1) Seed cache from SharedPreferences (sync, main-safe for theme).
        // 2) Room load + merge on settings-io thread.
        // 3) Only then attach Flow observation (never overwrite prefs before merge).
        cached = entityFromPrefs();

        executor.execute(() -> {
            try {
                SettingEntity entity = dao.get();
                if (entity == null) {
                    entity = entityFromPrefs();
                    dao.save(entity);
                } else {
                    mergePrefsInto(entity);
                    writePrefs(entity);
                    dao.save(entity);
                }
                cached = entity;
            } catch (Exception e) {
                Log.e(TAG, "bootstrap failed", e);
                if (cached == null) {
                    cached = new SettingEntity();
                }
            } finally {
                ready.countDown();
            }

            // Observe only after bootstrap so early Room emissions cannot clobber prefs.
            try {
                SettingFlowBridge.INSTANCE.collect(
                        dao.observe(),
                        entity -> {
                            if (entity != null) {
                                cached = entity;
                                writePrefs(entity);
                            }
                            return kotlin.Unit.INSTANCE;
                        }
                );
            } catch (Exception e) {
                Log.w(TAG, "observe bridge failed", e);
            }
        });
    }

    /**
     * Optional wait for Room bootstrap. Prefer applying theme via {@link #getThemeMode()}
     * from prefs without blocking Application.onCreate for long periods.
     */
    public void awaitReady(long timeoutMs) {
        try {
            ready.await(Math.max(50L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static SettingRepository getInstance(Context context) {
        if (INSTANCE == null) {
            synchronized (SettingRepository.class) {
                if (INSTANCE == null) {
                    INSTANCE = new SettingRepository(context);
                }
            }
        }
        return INSTANCE;
    }

    @Nullable
    public SettingEntity getCached() {
        return cached;
    }

    @NonNull
    public SettingEntity requireCached() {
        SettingEntity e = cached;
        return e != null ? e : entityFromPrefs();
    }

    @NonNull
    public ThemeMode getThemeMode() {
        SettingEntity e = cached;
        if (e != null && e.themeMode != null) return e.themeMode;
        return readThemeFromPrefs();
    }

    /** Persist theme immediately (commit) so next process start is correct before Room finishes. */
    public void setThemeMode(@NonNull ThemeMode mode) {
        ThemeMode m = mode != null ? mode : ThemeMode.SYSTEM;
        prefs.edit().putString(KEY_THEME, m.name()).commit();
        update(s -> s.themeMode = m);
    }

    public void update(@NonNull SettingMutator mutator) {
        executor.execute(() -> {
            try {
                if (cached == null) {
                    cached = entityFromPrefs();
                }
                SettingEntity updated = new SettingEntity(cached);
                mutator.mutate(updated);
                if (updated.themeMode == null) updated.themeMode = ThemeMode.SYSTEM;
                dao.save(updated);
                cached = updated;
                writePrefs(updated);
                Log.i(TAG, "settings saved theme=" + updated.themeMode
                        + " keepScreenOn=" + updated.keepScreenOn);
            } catch (Exception e) {
                Log.e(TAG, "Error updating settings", e);
            }
        });
    }

    /** Extra UI toggles not yet columns on SettingEntity — still durable. */
    public void putBoolean(@NonNull String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
    }

    public boolean getBoolean(@NonNull String key, boolean def) {
        return prefs.getBoolean(key, def);
    }

    public void putFloat(@NonNull String key, float value) {
        prefs.edit().putFloat(key, value).apply();
    }

    public float getFloat(@NonNull String key, float def) {
        return prefs.getFloat(key, def);
    }

    public void putInt(@NonNull String key, int value) {
        prefs.edit().putInt(key, value).apply();
    }

    public int getInt(@NonNull String key, int def) {
        return prefs.getInt(key, def);
    }

    // package keys for FragmentSettings
    public static final String K_GAPLESS = KEY_GAPLESS;
    public static final String K_CROSSFADE_MS = KEY_CROSSFADE_MS;
    public static final String K_AUTO_PAUSE = KEY_AUTO_PAUSE;
    public static final String K_RESUME_RECONNECT = KEY_RESUME_RECONNECT;
    public static final String K_LOCK_SCREEN = KEY_LOCK_SCREEN;
    public static final String K_REPLAY_GAIN = KEY_REPLAY_GAIN;

    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void writePrefs(@NonNull SettingEntity e) {
        SharedPreferences.Editor ed = prefs.edit();
        ThemeMode tm = e.themeMode != null ? e.themeMode : ThemeMode.SYSTEM;
        ed.putString(KEY_THEME, tm.name());
        ed.putBoolean(KEY_KEEP_SCREEN, e.keepScreenOn);
        ed.putBoolean(KEY_SHOW_LYRICS, e.showLyrics);
        ed.apply();
    }

    @NonNull
    private ThemeMode readThemeFromPrefs() {
        String v = prefs.getString(KEY_THEME, ThemeMode.SYSTEM.name());
        try {
            return ThemeMode.valueOf(v);
        } catch (Exception e) {
            return ThemeMode.SYSTEM;
        }
    }

    @NonNull
    private SettingEntity entityFromPrefs() {
        SettingEntity e = new SettingEntity();
        e.themeMode = readThemeFromPrefs();
        e.keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN, e.keepScreenOn);
        e.showLyrics = prefs.getBoolean(KEY_SHOW_LYRICS, e.showLyrics);
        return e;
    }

    private void mergePrefsInto(@NonNull SettingEntity entity) {
        // If prefs has a theme (user choice), prefer it when Room still has SYSTEM default
        // from an older incomplete write — always prefer explicit prefs string when present.
        if (prefs.contains(KEY_THEME)) {
            entity.themeMode = readThemeFromPrefs();
        }
        if (prefs.contains(KEY_KEEP_SCREEN)) {
            entity.keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN, entity.keepScreenOn);
        }
        if (prefs.contains(KEY_SHOW_LYRICS)) {
            entity.showLyrics = prefs.getBoolean(KEY_SHOW_LYRICS, entity.showLyrics);
        }
    }
}
