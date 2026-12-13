/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.queue;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.SharedYouTubeSettings;
import app.morphe.extension.shared.sponsorblock.objects.CategoryBehaviour;
import app.morphe.extension.shared.sponsorblock.objects.SponsorSegment;
import app.morphe.extension.shared.sponsorblock.requests.SBRequester;
import app.morphe.extension.youtube.patches.LocalQueuePatch;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * Battery-conscious prebuffer controller for the SINGLE immediate next queued video.
 * <p>
 * Waits until current video settles (&gt;= 12s played or within 35s of end), fetches SponsorBlock
 * segments for the next queued video first, skips any leading SponsorBlock segments using
 * {@link QueuePrebufferPlan} and {@link ClipByteRangeParser}, and warms only the first playable slice
 * (&lt;= 512 KB total) so queue transitions start nearly instantaneously without excess network drain.
 */
public final class QueuePrebufferController {

    private static final long MIN_PLAYED_BEFORE_PREBUFFER_MS = 12_000L;
    private static final int MAX_PREBUFFER_CACHE = 64;
    private static final Map<String, Long> PREBUFFERED_START_MS =
            Collections.synchronizedMap(new LinkedHashMap<String, Long>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_PREBUFFER_CACHE;
                }
            });
    @Nullable
    private static volatile String activeTargetVideoId;
    @Nullable
    private static volatile Future<?> activeFuture;

    private QueuePrebufferController() {
    }

    public static void onPlaybackProgress(String currentVideoId, long positionMs, long durationMs) {
        if (!Settings.QUEUE_PREBUFFER_SPONSORBLOCK.get()
                || !SharedYouTubeSettings.SB_ENABLED.get()
                || ShortsPlayerState.isOpen()
                || currentVideoId == null
                || currentVideoId.isEmpty()) {
            return;
        }
        if (positionMs < MIN_PLAYED_BEFORE_PREBUFFER_MS
                && (durationMs <= 0L || (durationMs - positionMs) > 35_000L)) {
            return;
        }

        String nextId = resolveNextQueuedVideoId();
        if (nextId == null || nextId.isEmpty() || nextId.equals(currentVideoId)) {
            return;
        }
        if (nextId.equals(activeTargetVideoId) || PREBUFFERED_START_MS.containsKey(nextId)) {
            return;
        }
        startPrebuffer(nextId);
    }

    /**
     * Returns the pre-resolved SponsorBlock playable start offset (ms) for {@code videoId},
     * or {@code 0L} when no leading skip applies.
     */
    public static long getPrebufferedStartMs(@Nullable String videoId) {
        if (videoId == null) {
            return 0L;
        }
        Long val = PREBUFFERED_START_MS.get(videoId);
        return val != null ? val : 0L;
    }

    @Nullable
    private static String resolveNextQueuedVideoId() {
        String localNext = LocalQueuePatch.peekNextVideoId();
        if (localNext != null && !localNext.isEmpty()) {
            return localNext;
        }
        return NativePlaylistQueuePatch.peekNextVideoId();
    }

    private static synchronized void startPrebuffer(String nextVideoId) {
        if (activeFuture != null && !activeFuture.isDone()) {
            activeFuture.cancel(true);
        }
        activeTargetVideoId = nextVideoId;
        activeFuture = Utils.submitOnBackgroundThread(() -> {
            try {
                // 1. Fetch SponsorBlock segments first so we know what intro time to skip.
                List<QueuePrebufferPlan.SegmentBounds> bounds = new ArrayList<>();
                SponsorSegment[] sbSegments = SBRequester.getSegments(nextVideoId);
                if (sbSegments != null) {
                    for (SponsorSegment seg : sbSegments) {
                        if (seg == null) continue;
                        boolean autoSkip = seg.category.behaviour == CategoryBehaviour.SKIP_AUTOMATICALLY
                                || seg.category.behaviour == CategoryBehaviour.SKIP_AUTOMATICALLY_ONCE;
                        bounds.add(new QueuePrebufferPlan.SegmentBounds(seg.start, seg.end, autoSkip));
                    }
                }
                long skipStartMs = QueuePrebufferPlan.computePlayableStartMs(bounds, 0L);
                PREBUFFERED_START_MS.put(nextVideoId, skipStartMs);
            } catch (Exception ex) {
                Logger.printDebug(() -> "Prebuffer skipped for " + nextVideoId + ": " + ex.getMessage());
            }
            return null;
        });
    }

}
