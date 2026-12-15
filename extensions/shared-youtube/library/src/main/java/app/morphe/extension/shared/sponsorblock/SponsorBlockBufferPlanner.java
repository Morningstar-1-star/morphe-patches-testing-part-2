/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.sponsorblock;

import androidx.annotation.Nullable;

import java.util.List;

import app.morphe.extension.shared.sponsorblock.objects.CategoryBehaviour;
import app.morphe.extension.shared.sponsorblock.objects.SponsorSegment;

/**
 * Pure SponsorBlock-aware lookahead buffer cap planner.
 * <p>
 * Prevents ExoPlayer and SABR from downloading 40–120 seconds of upcoming auto-skipped
 * SponsorBlock segments (Sponsor, Intro, Outro, Filler, etc.) while keeping a safety cushion
 * before the segment starts so playback never stutters or stalls.
 */
public final class SponsorBlockBufferPlanner {

    public static final long UNLIMITED_CAP_MS = -1L;
    public static final long MIN_THROTTLED_SEGMENT_MS = 4_000L;
    public static final long SAFETY_CUSHION_MS = 1_800L;
    public static final long MIN_CAP_MS = 4_000L;
    public static final long MAX_LOOKAHEAD_WINDOW_MS = 90_000L;
    private static final long LOAD_CONTROL_PAUSE_REPORT_US = 180_000_000L;

    public record SegmentWindow(long startMs, long endMs, boolean autoSkip) {
    }

    private static volatile long activeCapMs = UNLIMITED_CAP_MS;
    private static volatile boolean enabled = true;

    private SponsorBlockBufferPlanner() {
    }

    public static void setEnabled(boolean isEnabled) {
        enabled = isEnabled;
        if (!isEnabled) {
            activeCapMs = UNLIMITED_CAP_MS;
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static long getActiveCapMs() {
        return enabled ? activeCapMs : UNLIMITED_CAP_MS;
    }

    public static void setActiveCapMs(long capMs) {
        activeCapMs = capMs > 0L ? Math.max(MIN_CAP_MS, capMs) : UNLIMITED_CAP_MS;
    }

    public static void clearActiveCap() {
        activeCapMs = UNLIMITED_CAP_MS;
    }

    /**
     * Updates the active readahead cap from live SponsorBlock segments.
     */
    public static long updateFromSegments(
            @Nullable SponsorSegment[] segments,
            long currentTimeMs,
            long videoLengthMs,
            boolean sbEnabled,
            boolean isAdVisible,
            boolean isWhitelisted
    ) {
        if (!enabled || !sbEnabled || isAdVisible || isWhitelisted
                || segments == null || segments.length == 0 || currentTimeMs < 0L) {
            activeCapMs = UNLIMITED_CAP_MS;
            return UNLIMITED_CAP_MS;
        }

        long bestStartMs = Long.MAX_VALUE;
        for (SponsorSegment seg : segments) {
            if (seg == null) continue;
            if (seg.category.behaviour != CategoryBehaviour.SKIP_AUTOMATICALLY
                    && seg.category.behaviour != CategoryBehaviour.SKIP_AUTOMATICALLY_ONCE) {
                continue;
            }
            if (seg.end <= currentTimeMs) continue;
            if (seg.length() < MIN_THROTTLED_SEGMENT_MS) continue;
            if (!seg.shouldAutoSkip()) continue;

            // Already inside an auto-skip segment: never throttle, let skip/undo complete freely.
            if (seg.start <= currentTimeMs) {
                activeCapMs = UNLIMITED_CAP_MS;
                return UNLIMITED_CAP_MS;
            }

            if (seg.start < bestStartMs) {
                bestStartMs = seg.start;
            }
        }

        long cap = computeCapForNextStartMs(bestStartMs, currentTimeMs, videoLengthMs);
        activeCapMs = cap;
        return cap;
    }

    /**
     * Pure planner method suitable for unit testing without Android dependencies.
     */
    public static long computeCapMs(
            @Nullable List<SegmentWindow> segments,
            long currentTimeMs,
            long videoLengthMs,
            boolean sbEnabled,
            boolean featureEnabled,
            boolean isAdVisible,
            boolean isWhitelisted
    ) {
        if (!sbEnabled || !featureEnabled || isAdVisible || isWhitelisted
                || segments == null || segments.isEmpty() || currentTimeMs < 0L) {
            return UNLIMITED_CAP_MS;
        }

        long bestStartMs = Long.MAX_VALUE;
        for (SegmentWindow seg : segments) {
            if (seg == null || !seg.autoSkip()) continue;
            if (seg.endMs() <= currentTimeMs) continue;
            if (seg.endMs() - seg.startMs() < MIN_THROTTLED_SEGMENT_MS) continue;
            if (seg.startMs() <= currentTimeMs) {
                return UNLIMITED_CAP_MS;
            }
            if (seg.startMs() < bestStartMs) {
                bestStartMs = seg.startMs();
            }
        }

        return computeCapForNextStartMs(bestStartMs, currentTimeMs, videoLengthMs);
    }

    private static long computeCapForNextStartMs(long bestStartMs, long currentTimeMs, long videoLengthMs) {
        if (bestStartMs == Long.MAX_VALUE) {
            return UNLIMITED_CAP_MS;
        }
        if (videoLengthMs > 0L && bestStartMs >= videoLengthMs - 1_500L) {
            return UNLIMITED_CAP_MS;
        }
        long distanceMs = bestStartMs - currentTimeMs;
        if (distanceMs > MAX_LOOKAHEAD_WINDOW_MS) {
            return UNLIMITED_CAP_MS;
        }
        return Math.max(MIN_CAP_MS, distanceMs + SAFETY_CUSHION_MS);
    }

    /**
     * Adjusts {@code bufferedUs} for {@code DefaultLoadControl.shouldContinueLoading}:
     * when an active SponsorBlock cap is reached, reports >= 180s buffered so ExoPlayer
     * pauses fetching wasted sponsor chunks until SponsorBlock skips past the segment.
     */
    public static long applyLoadControlCap(long bufferedUs, long normalScaledBufferedUs, long capMs) {
        if (capMs <= 0L) {
            return normalScaledBufferedUs;
        }
        long capUs = capMs * 1_000L;
        if (bufferedUs >= capUs) {
            return Math.max(bufferedUs, LOAD_CONTROL_PAUSE_REPORT_US);
        }
        return normalScaledBufferedUs;
    }
}
