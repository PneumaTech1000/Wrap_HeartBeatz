package com.giga.tech1000.media_player.utils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.giga.tech1000.media_player.models.Song;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure library song diff (no Room / executor).
 * Mirrors {@link com.giga.tech1000.media_player.database.library.LibraryRepository#diffUpdateSongs}
 * classification: new / updated / deleted.
 */
public final class LibrarySongDiff {

    private LibrarySongDiff() {}

    /**
     * @param dbSongs      current DB rows
     * @param deviceSongs  MediaStore scan batch (may be partial if not full rescan)
     * @param allValidIds  when non-null, any DB id not in this set is deleted
     */
    @NonNull
    public static DiffResult compute(
            @NonNull List<Song> dbSongs,
            @NonNull List<Song> deviceSongs,
            @Nullable Set<Long> allValidIds) {

        List<Long> newIds = new ArrayList<>();
        List<Long> updatedIds = new ArrayList<>();
        List<Long> deletedIds = new ArrayList<>();

        Map<Long, Song> dbMap = new HashMap<>();
        for (Song s : dbSongs) {
            if (s != null) dbMap.put(s.getId(), s);
        }

        Set<Long> seenDevice = new HashSet<>();
        for (Song deviceSong : deviceSongs) {
            if (deviceSong == null) continue;
            long id = deviceSong.getId();
            seenDevice.add(id);
            Song dbSong = dbMap.get(id);
            if (dbSong == null) {
                newIds.add(id);
            } else if (!dbSong.semanticEquals(deviceSong)) {
                updatedIds.add(id);
            }
        }

        if (allValidIds != null) {
            for (Song dbSong : dbSongs) {
                if (dbSong == null) continue;
                if (!allValidIds.contains(dbSong.getId())) {
                    deletedIds.add(dbSong.getId());
                }
            }
        }

        return new DiffResult(newIds, updatedIds, deletedIds);
    }
}
