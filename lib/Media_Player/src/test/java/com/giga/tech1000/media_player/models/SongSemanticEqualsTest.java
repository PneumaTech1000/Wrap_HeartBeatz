package com.giga.tech1000.media_player.models;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Library identity used by scan diff — title/path/track metadata must matter.
 */
public class SongSemanticEqualsTest {

    private static Song base() {
        Song s = new Song();
        s.setId(42L);
        s.setTitle("Track A");
        s.setDisplayName("Track A.mp3");
        s.setArtist("Artist");
        s.setAlbum("Album");
        s.setAlbumArtist("Album Artist");
        s.setDuration(200_000L);
        s.setArtistId(1L);
        s.setAlbumId(2L);
        s.setFolderId(3L);
        s.setTrackNumber(1);
        s.setDiscNumber(1);
        s.setMimeType("audio/mpeg");
        s.setData("/storage/emulated/0/Music/a.mp3");
        return s;
    }

    @Test
    public void identical_equal() {
        assertTrue(base().semanticEquals(base()));
    }

    @Test
    public void titleChange_notEqual() {
        Song a = base();
        Song b = Song.copy(a);
        b.setTitle("Track B");
        assertFalse(a.semanticEquals(b));
    }

    @Test
    public void trackNumberChange_notEqual() {
        Song a = base();
        Song b = Song.copy(a);
        b.setTrackNumber(7);
        assertFalse(a.semanticEquals(b));
    }

    @Test
    public void discNumberChange_notEqual() {
        Song a = base();
        Song b = Song.copy(a);
        b.setDiscNumber(2);
        assertFalse(a.semanticEquals(b));
    }

    @Test
    public void albumArtistChange_notEqual() {
        Song a = base();
        Song b = Song.copy(a);
        b.setAlbumArtist("Other");
        assertFalse(a.semanticEquals(b));
    }

    @Test
    public void pathChange_notEqual() {
        Song a = base();
        Song b = Song.copy(a);
        b.setData("/storage/emulated/0/Music/other.mp3");
        assertFalse(a.semanticEquals(b));
    }

    @Test
    public void durationChange_notEqual() {
        Song a = base();
        Song b = Song.copy(a);
        b.setDuration(199_000L);
        assertFalse(a.semanticEquals(b));
    }

    @Test
    public void sizeAlone_doesNotAffectSemanticEquals() {
        // size is not part of semanticEquals — intentional for tag-only updates
        Song a = base();
        Song b = Song.copy(a);
        b.setSize(a.getSize() + 100);
        assertTrue(a.semanticEquals(b));
    }
}
