package com.giga.tech1000.media_player.utils;

import com.giga.tech1000.media_player.models.Song;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pure scan diff classification — new / updated / deleted.
 */
public class LibrarySongDiffTest {

    private static Song song(long id, String title) {
        Song s = new Song();
        s.setId(id);
        s.setTitle(title);
        s.setDisplayName(title + ".mp3");
        s.setDuration(1000L);
        s.setData("/music/" + id + ".mp3");
        return s;
    }

    @Test
    public void empty_noChanges() {
        DiffResult r = LibrarySongDiff.compute(
                Collections.emptyList(), Collections.emptyList(), null);
        assertFalse(r.hasAnyChange());
    }

    @Test
    public void newSong_detected() {
        List<Song> db = Collections.singletonList(song(1, "A"));
        List<Song> device = Arrays.asList(song(1, "A"), song(2, "B"));
        DiffResult r = LibrarySongDiff.compute(db, device, null);
        assertEquals(Collections.singletonList(2L), r.newSongIds);
        assertTrue(r.updatedSongIds.isEmpty());
        assertTrue(r.deletedSongIds.isEmpty());
    }

    @Test
    public void updatedSong_whenSemanticDiffers() {
        Song dbSong = song(1, "Old");
        Song deviceSong = song(1, "New");
        DiffResult r = LibrarySongDiff.compute(
                Collections.singletonList(dbSong),
                Collections.singletonList(deviceSong),
                null);
        assertTrue(r.newSongIds.isEmpty());
        assertEquals(Collections.singletonList(1L), r.updatedSongIds);
    }

    @Test
    public void unchanged_notInUpdated() {
        Song s = song(1, "Same");
        DiffResult r = LibrarySongDiff.compute(
                Collections.singletonList(s),
                Collections.singletonList(Song.copy(s)),
                null);
        assertFalse(r.hasAnyChange());
    }

    @Test
    public void deleted_whenMissingFromValidIds() {
        List<Song> db = Arrays.asList(song(1, "A"), song(2, "B"));
        List<Song> device = Collections.singletonList(song(1, "A"));
        Set<Long> valid = new HashSet<>(Collections.singletonList(1L));
        DiffResult r = LibrarySongDiff.compute(db, device, valid);
        assertEquals(Collections.singletonList(2L), r.deletedSongIds);
        assertTrue(r.newSongIds.isEmpty());
    }

    @Test
    public void noDeletion_withoutValidIdSet() {
        List<Song> db = Arrays.asList(song(1, "A"), song(2, "B"));
        List<Song> device = Collections.singletonList(song(1, "A"));
        DiffResult r = LibrarySongDiff.compute(db, device, null);
        assertTrue(r.deletedSongIds.isEmpty());
    }

    @Test
    public void combined_newUpdateDelete() {
        Song db1 = song(1, "Keep");
        Song db2 = song(2, "OldTitle");
        Song db3 = song(3, "Gone");
        Song dev1 = song(1, "Keep");
        Song dev2 = song(2, "NewTitle");
        Song dev4 = song(4, "Fresh");
        Set<Long> valid = new HashSet<>(Arrays.asList(1L, 2L, 4L));
        DiffResult r = LibrarySongDiff.compute(
                Arrays.asList(db1, db2, db3),
                Arrays.asList(dev1, dev2, dev4),
                valid);
        assertEquals(Collections.singletonList(4L), r.newSongIds);
        assertEquals(Collections.singletonList(2L), r.updatedSongIds);
        assertEquals(Collections.singletonList(3L), r.deletedSongIds);
        assertTrue(r.hasAnyChange());
    }
}
