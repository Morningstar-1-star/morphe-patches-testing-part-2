/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.sponsorblock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import app.morphe.extension.shared.sponsorblock.SponsorBlockBufferPlanner.SegmentWindow;

public class SponsorBlockBufferPlannerTest {

    @Test
    public void capsReadaheadJustPastUpcomingAutoSkipStart() {
        List<SegmentWindow> segs = List.of(
                new SegmentWindow(60_000L, 120_000L, true)
        );
        // At 45s: 15s until sponsor + 1.8s safety cushion = 16.8s cap
        long cap = SponsorBlockBufferPlanner.computeCapMs(
                segs, 45_000L, 600_000L, true, true, false, false);
        assertEquals(16_800L, cap);
    }

    @Test
    public void neverThrottlesInsideSegmentOrShortSegmentsOrManual() {
        List<SegmentWindow> inside = List.of(new SegmentWindow(40_000L, 90_000L, true));
        assertEquals(SponsorBlockBufferPlanner.UNLIMITED_CAP_MS,
                SponsorBlockBufferPlanner.computeCapMs(inside, 45_000L, 600_000L, true, true, false, false));

        List<SegmentWindow> tiny = List.of(new SegmentWindow(50_000L, 52_500L, true));
        assertEquals(SponsorBlockBufferPlanner.UNLIMITED_CAP_MS,
                SponsorBlockBufferPlanner.computeCapMs(tiny, 45_000L, 600_000L, true, true, false, false));

        List<SegmentWindow> manual = List.of(new SegmentWindow(50_000L, 80_000L, false));
        assertEquals(SponsorBlockBufferPlanner.UNLIMITED_CAP_MS,
                SponsorBlockBufferPlanner.computeCapMs(manual, 45_000L, 600_000L, true, true, false, false));
    }

    @Test
    public void loadControlReportsFullBufferOnceCapReached() {
        long capMs = 16_800L;
        long underCap = SponsorBlockBufferPlanner.applyLoadControlCap(10_000_000L, 5_000_000L, capMs);
        assertEquals(5_000_000L, underCap);

        long overCap = SponsorBlockBufferPlanner.applyLoadControlCap(17_000_000L, 8_500_000L, capMs);
        assertTrue(overCap >= 180_000_000L);
    }
}
