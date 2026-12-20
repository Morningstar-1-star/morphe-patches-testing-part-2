/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import app.morphe.extension.youtube.patches.PlaylistOptimisticRemover;

public class WatchedCleanupPolicyTest {

    @Test
    public void thresholdComputesAccurateWatchPercentage() {
        assertEquals(0, VideoProgressStore.computePercent(5_000L, 10_000L, false)); // too short (<25s)
        assertEquals(80, VideoProgressStore.computePercent(80_000L, 100_000L, false));
        assertEquals(90, VideoProgressStore.computePercent(90_000L, 100_000L, false));
        assertEquals(100, VideoProgressStore.computePercent(97_500L, 100_000L, false));
        assertEquals(100, VideoProgressStore.computePercent(1_000L, 0L, true));
    }

    @Test
    public void thresholdIndependentChecksWorkCleanly() {
        assertTrue(VideoProgressStore.hasReachedThreshold(80, 80));
        assertFalse(VideoProgressStore.hasReachedThreshold(85, 90));
        assertTrue(VideoProgressStore.hasReachedThreshold(92, 90));
        assertFalse(VideoProgressStore.hasReachedThreshold(95, 100));
        assertTrue(VideoProgressStore.hasReachedThreshold(100, 100));
    }

    @Test
    public void optimisticTombstonePreventsBounceBack() {
        PlaylistOptimisticRemover.markRemovedSilently("WL", "testVid12345");
        assertTrue(PlaylistOptimisticRemover.isOptimisticallyRemoved("WL", "testVid12345"));
        assertFalse(PlaylistOptimisticRemover.isOptimisticallyRemoved("WL", "otherVid9999"));
    }
}
