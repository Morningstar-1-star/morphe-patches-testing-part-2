/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.queue;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure SponsorBlock-aware start-time planner for queue prebuffering.
 * Chains adjacent/overlapping skippable segments at the beginning of the next queued video
 * so prebuffering targets the first genuinely playable frame instead of wasting data on skipped intros.
 */
public final class QueuePrebufferPlan {

    public record SegmentBounds(long startMs, long endMs, boolean autoSkip) {
    }

    private static final long INTRO_TOUCH_TOLERANCE_MS = 1_500L;

    private QueuePrebufferPlan() {
    }

    /**
     * Computes the earliest playable timestamp (in ms) for a queued video given its SponsorBlock segments.
     */
    public static long computePlayableStartMs(@Nullable List<SegmentBounds> segments, long durationMs) {
        if (segments == null || segments.isEmpty()) {
            return 0L;
        }
        List<SegmentBounds> skippable = new ArrayList<>();
        for (SegmentBounds seg : segments) {
            if (seg != null && seg.autoSkip() && seg.endMs() > seg.startMs() && seg.startMs() >= 0L) {
                skippable.add(seg);
            }
        }
        if (skippable.isEmpty()) {
            return 0L;
        }
        skippable.sort(Comparator.comparingLong(SegmentBounds::startMs));

        long cursorMs = 0L;
        for (SegmentBounds seg : skippable) {
            if (seg.startMs() <= cursorMs + INTRO_TOUCH_TOLERANCE_MS && seg.endMs() > cursorMs) {
                cursorMs = seg.endMs();
            } else if (seg.startMs() > cursorMs + INTRO_TOUCH_TOLERANCE_MS) {
                break;
            }
        }
        if (durationMs > 0L && cursorMs >= durationMs - 2_000L) {
            return Math.max(0L, durationMs - 2_000L);
        }
        return Math.max(0L, cursorMs);
    }
}
