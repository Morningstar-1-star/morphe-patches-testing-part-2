/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.queue;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;

public class QueuePrebufferPlanTest {

    @Test
    public void computesPlayableStartSkippingMergedIntroSponsorSegments() {
        List<QueuePrebufferPlan.SegmentBounds> segments = List.of(
                new QueuePrebufferPlan.SegmentBounds(0L, 14_000L, true),
                new QueuePrebufferPlan.SegmentBounds(13_800L, 26_500L, true),
                new QueuePrebufferPlan.SegmentBounds(40_000L, 55_000L, true)
        );
        assertEquals(26_500L, QueuePrebufferPlan.computePlayableStartMs(segments, 0L));
    }

    @Test
    public void respectsManualOrNonAutoSkipSegments() {
        List<QueuePrebufferPlan.SegmentBounds> segments = List.of(
                new QueuePrebufferPlan.SegmentBounds(0L, 18_000L, false)
        );
        assertEquals(0L, QueuePrebufferPlan.computePlayableStartMs(segments, 0L));
    }
}
