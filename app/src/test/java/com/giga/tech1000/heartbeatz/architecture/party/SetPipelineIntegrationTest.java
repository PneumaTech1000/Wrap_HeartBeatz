package com.giga.tech1000.heartbeatz.architecture.party;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.giga.tech1000.heartbeatz.architecture.timeengine.SetTimelineMath;

import org.junit.Test;

/**
 * Host → SET packet → guest ideal-position pipeline without Firebase/Media3.
 * Guards regressions in schedule identity, sticky URL, and epoch math.
 */
public class SetPipelineIntegrationTest {

    @Test
    public void heartbeat_sameSchedule_doesNotLookLikeNewSchedule() {
        long highest = 100L;
        long incoming = 100L;
        assertFalse(SetTimelineMath.isStaleScheduleId(incoming, highest));
        boolean isNew = incoming > highest;
        assertFalse(isNew);
    }

    @Test
    public void newScheduleId_isDetectedBeforeHighWaterUpdate() {
        long previousHighest = 100L;
        long incoming = 101L;
        boolean isNew = incoming > previousHighest;
        assertTrue(isNew);
        long updatedHighest = isNew ? incoming : previousHighest;
        assertEquals(101L, updatedHighest);
        assertFalse(SetTimelineMath.isStaleScheduleId(incoming, previousHighest));
    }

    @Test
    public void staleSchedule_isRejected() {
        assertTrue(SetTimelineMath.isStaleScheduleId(50L, 100L));
    }

    @Test
    public void stickyMedia_keepsUrlWhenHeartbeatOmitsIt() {
        SetStickyMedia.Result r = SetStickyMedia.apply(
                null, null, null,
                "https://cdn.example/parties/p1/tracks/a.mp3",
                "parties/p1/tracks/a.mp3");
        assertEquals("https://cdn.example/parties/p1/tracks/a.mp3", r.mediaUrl);
        assertTrue(r.hasPlayableUrl);
    }

    @Test
    public void stickyMedia_replacesOnExplicitNewUrl() {
        SetStickyMedia.Result r = SetStickyMedia.apply(
                "https://cdn.example/new.mp3", "key-new", null,
                "https://cdn.example/old.mp3", "key-old");
        assertEquals("https://cdn.example/new.mp3", r.mediaUrl);
        assertEquals("key-new", r.objectKey);
    }

    @Test
    public void idealPosition_fromEpoch_advancesWithServerClock() {
        long ideal = SetTimelineMath.idealFromEpoch(
                /*epochMediaMs*/ 10_000L,
                /*epochServerMs*/ 1_000_000L,
                /*serverNowMs*/ 1_005_000L,
                /*playing*/ true,
                /*durationMs*/ 0L);
        assertEquals(15_000L, ideal);
    }

    @Test
    public void idealPosition_paused_freezesAtEpochMedia() {
        long ideal = SetTimelineMath.idealFromEpoch(
                10_000L, 1_000_000L, 1_030_000L, false, 0L);
        assertEquals(10_000L, ideal);
    }

    @Test
    public void pipeline_trackChange_thenHeartbeat_keepsPlayableUrl() {
        // Track A published with URL
        SetStickyMedia.Result first = SetStickyMedia.apply(
                "https://cdn.example/a.mp3", "key-a", null, null, null);
        assertTrue(first.hasPlayableUrl);
        // Heartbeat omits URL — guest still has sticky
        SetStickyMedia.Result hb = SetStickyMedia.apply(
                null, null, null, first.stickyUrl, first.stickyObjectKey);
        assertEquals("https://cdn.example/a.mp3", hb.mediaUrl);
        // Track B replaces sticky
        SetStickyMedia.Result next = SetStickyMedia.apply(
                "https://cdn.example/b.mp3", "key-b", null,
                hb.stickyUrl, hb.stickyObjectKey);
        assertEquals("https://cdn.example/b.mp3", next.mediaUrl);
        assertEquals("key-b", next.objectKey);
    }
}
