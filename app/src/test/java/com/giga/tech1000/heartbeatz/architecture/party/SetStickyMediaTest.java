package com.giga.tech1000.heartbeatz.architecture.party;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Sticky URL / scheduleId rules for guest SET ingest.
 */
public class SetStickyMediaTest {

    @Test
    public void heartbeatWithoutUrl_keepsSticky() {
        SetStickyMedia.Result r = SetStickyMedia.apply(
                null, null, null,
                "https://cdn.example/track.mp3", "parties/p/tracks/1.mp3");
        assertEquals("https://cdn.example/track.mp3", r.mediaUrl);
        assertEquals("parties/p/tracks/1.mp3", r.objectKey);
        assertTrue(r.hasPlayableUrl);
        assertEquals("https://cdn.example/track.mp3", r.stickyUrl);
    }

    @Test
    public void emptyUrl_usesSticky() {
        SetStickyMedia.Result r = SetStickyMedia.apply(
                "", "", null,
                "https://cdn.example/a.mp3", "key-a");
        assertEquals("https://cdn.example/a.mp3", r.mediaUrl);
        assertEquals("key-a", r.objectKey);
        assertTrue(r.hasPlayableUrl);
    }

    @Test
    public void newUrl_updatesSticky() {
        SetStickyMedia.Result r = SetStickyMedia.apply(
                "https://cdn.example/b.mp3", "key-b", null,
                "https://cdn.example/a.mp3", "key-a");
        assertEquals("https://cdn.example/b.mp3", r.mediaUrl);
        assertEquals("key-b", r.objectKey);
        assertEquals("https://cdn.example/b.mp3", r.stickyUrl);
        assertEquals("key-b", r.stickyObjectKey);
        assertTrue(r.hasPlayableUrl);
    }

    @Test
    public void lanOnly_countsAsPlayable_withoutCloudSticky() {
        SetStickyMedia.Result r = SetStickyMedia.apply(
                null, null, "http://192.168.1.10:18765/t/1.mp3",
                null, null);
        assertNull(r.mediaUrl);
        assertTrue(r.hasPlayableUrl);
    }

    @Test
    public void noUrlAnywhere_notPlayable() {
        SetStickyMedia.Result r = SetStickyMedia.apply(null, null, null, null, null);
        assertFalse(r.hasPlayableUrl);
    }

    @Test
    public void isNewSchedule_detectsBump() {
        assertTrue(SetStickyMedia.isNewSchedule(0, 100));
        assertTrue(SetStickyMedia.isNewSchedule(100, 101));
        assertFalse(SetStickyMedia.isNewSchedule(100, 100));
        assertFalse(SetStickyMedia.isNewSchedule(100, 0));
    }
}
