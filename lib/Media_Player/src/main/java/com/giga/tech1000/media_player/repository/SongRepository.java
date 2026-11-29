package com.giga.tech1000.media_player.repository;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.media_player.models.Song;

import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-memory {@link LibraryCatalog} implementation.
 * <p>
 * <b>Composition:</b> create via {@link #create()}, install once from
 * {@code AppContainer} with {@link #install(SongRepository)}. Media_Player
 * call sites may still use {@link #getInstance()} which returns the installed
 * process instance (never a second hidden catalog).
 */
public final class SongRepository implements LibraryCatalog {

    public static final String TAG = "SongRepository";

    private static volatile SongRepository INSTANCE;
    private static final AtomicBoolean INSTALLED_FROM_APP = new AtomicBoolean(false);

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SongRepository");
        t.setDaemon(true);
        return t;
    });
    private final MutableLiveData<TreeMap<Integer, Song>> allSongs = new MutableLiveData<>();

    private SongRepository() {}

    /** Factory for the composition root. */
    @NonNull
    public static SongRepository create() {
        return new SongRepository();
    }

    /**
     * Install the process-wide catalog from {@code AppContainer}.
     * Safe to call once at app start; subsequent calls with the same instance are no-ops.
     */
    public static void install(@NonNull SongRepository repository) {
        synchronized (SongRepository.class) {
            if (INSTANCE == repository) {
                INSTALLED_FROM_APP.set(true);
                return;
            }
            if (INSTANCE != null && INSTANCE != repository) {
                Log.w(TAG, "Replacing SongRepository instance (previous will shutdown)");
                try {
                    INSTANCE.shutdown();
                } catch (Exception e) {
                    Log.w(TAG, "shutdown previous failed", e);
                }
            }
            INSTANCE = repository;
            INSTALLED_FROM_APP.set(true);
            Log.i(TAG, "LibraryCatalog installed from AppContainer");
        }
    }

    /**
     * Process catalog. Prefer {@code AppContainer.libraryCatalog()} in app code.
     * Returns the installed instance; only creates a fallback if app install was skipped
     * (tests / early process).
     */
    @NonNull
    public static SongRepository getInstance() {
        SongRepository local = INSTANCE;
        if (local != null) return local;
        synchronized (SongRepository.class) {
            if (INSTANCE == null) {
                Log.w(TAG, "getInstance before AppContainer.install — creating fallback catalog");
                INSTANCE = new SongRepository();
            }
            return INSTANCE;
        }
    }

    /** True when {@link #install} was invoked (production path). */
    public static boolean isInstalledFromApp() {
        return INSTALLED_FROM_APP.get();
    }

    @Override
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

    @Override
    public void setSongs(@Nullable List<Song> songs) {
        executor.execute(() -> {
            try {
                TreeMap<Integer, Song> songTreeMap = new TreeMap<>();
                if (songs != null) {
                    for (Song song : songs) {
                        if (song != null) {
                            songTreeMap.put((int) song.getId(), song);
                        }
                    }
                }
                allSongs.postValue(songTreeMap);
            } catch (Exception e) {
                Log.e(TAG, "Error setting songs", e);
            }
        });
    }

    @Override
    public void loadSongs(@Nullable TreeMap<Integer, Song> songTreeMap) {
        executor.execute(() -> {
            try {
                allSongs.postValue(songTreeMap != null ? songTreeMap : new TreeMap<>());
            } catch (Exception e) {
                Log.e(TAG, "Error loading songs", e);
            }
        });
    }

    @NonNull
    @Override
    public TreeMap<Integer, Song> getCachedSongs() {
        TreeMap<Integer, Song> value = allSongs.getValue();
        return value != null ? value : new TreeMap<>();
    }

    @NonNull
    @Override
    public LiveData<TreeMap<Integer, Song>> getSongs() {
        return allSongs;
    }
}
