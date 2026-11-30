package com.giga.tech1000.media_player.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;

import com.giga.tech1000.media_player.models.Song;

import java.util.List;
import java.util.TreeMap;

/**
 * Process-wide song index (in-memory catalog after MediaStore / Room load).
 * Obtained from the app composition root — not constructed ad hoc in UI.
 *
 * @see SongRepository
 */
public interface LibraryCatalog {

    /** Live updates when the catalog is reloaded. */
    @NonNull
    LiveData<TreeMap<Integer, Song>> getSongs();

    /** Snapshot; never null (empty map if not loaded). */
    @NonNull
    TreeMap<Integer, Song> getCachedSongs();

    /** Replace catalog from a full TreeMap (scanner / observers). */
    void loadSongs(@Nullable TreeMap<Integer, Song> songTreeMap);

    /** Replace catalog from a list of songs. */
    void setSongs(@Nullable List<Song> songs);

    /** Release background work (app shutdown). */
    void shutdown();
}
