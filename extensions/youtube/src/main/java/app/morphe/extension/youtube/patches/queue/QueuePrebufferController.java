/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.queue;

import androidx.annotation.Nullable;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.downloads.ClipByteRangeParser;
import app.morphe.extension.shared.downloads.DownloadFormatOption;
import app.morphe.extension.shared.downloads.DownloadFormatSelector;
import app.morphe.extension.shared.downloads.DownloadStreamResolver;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.Format;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.StreamingData;
import app.morphe.extension.shared.patches.BaseInAppDownloadsPatch;
import app.morphe.extension.shared.settings.SharedYouTubeSettings;
import app.morphe.extension.shared.sponsorblock.objects.CategoryBehaviour;
import app.morphe.extension.shared.sponsorblock.objects.SponsorSegment;
import app.morphe.extension.shared.sponsorblock.requests.SBRequester;
import app.morphe.extension.shared.spoof.requests.StreamingDataRequest;
import app.morphe.extension.youtube.patches.LocalQueuePatch;
import app.morphe.extension.youtube.patches.VideoInformation;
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
    private static final int PREWARM_RANGE_BYTES = 384 * 1024;
    private static final Map<String, Long> PREBUFFERED_START_MS = new ConcurrentHashMap<>();
    @Nullable
    private static volatile String activeTargetVideoId;
    @Nullable
    private static volatile Future<?> activeFuture;

    private QueuePrebufferController() {
    }

    public static void onPlaybackProgress(String currentVideoId, long positionMs, long durationMs) {
        if (!Settings.QUEUE_PREBUFFER_SPONSORBLOCK.get()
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

                if (Thread.currentThread().isInterrupted()) {
                    return null;
                }

                // 2. Warm PlayerResponse + playable start stream head without pulling full files.
                StreamingDataRequest.StreamData streams = StreamingDataRequest.fetchRequestForDownload(
                        nextVideoId,
                        BaseInAppDownloadsPatch.DOWNLOAD_CLIENTS,
                        BaseInAppDownloadsPatch.DOWNLOAD_CLIENTS.get(0)
                ).getStream();
                if (streams == null || Thread.currentThread().isInterrupted()) {
                    return null;
                }

                PlayerResponse response = PlayerResponse.parseFrom(streams.streamingData());
                if (!response.hasStreamingData()) {
                    return null;
                }
                StreamingData sd = response.getStreamingData();
                String targetUrl = findPreferredPrewarmUrl(sd);
                if (targetUrl != null && !targetUrl.isEmpty() && !Thread.currentThread().isInterrupted()) {
                    warmByteRange(targetUrl, streams.client().getUserAgent(), skipStartMs);
                }
            } catch (Exception ex) {
                Logger.printDebug(() -> "Prebuffer skipped for " + nextVideoId + ": " + ex.getMessage());
            }
            return null;
        });
    }

    @Nullable
    private static String findPreferredPrewarmUrl(StreamingData sd) {
        for (Format f : sd.getAdaptiveFormatsList()) {
            if (f.hasUrl() && !f.getUrl().isEmpty() && f.hasMimeType()
                    && f.getMimeType().startsWith("video/mp4")
                    && f.getHeight() >= 480 && f.getHeight() <= 1080) {
                return f.getUrl();
            }
        }
        for (Format f : sd.getFormatsList()) {
            if (f.hasUrl() && !f.getUrl().isEmpty()) {
                return f.getUrl();
            }
        }
        return null;
    }

    private static void warmByteRange(String url, String ua, long skipStartMs) {
        try {
            byte[] header = fetchSlice(url, ua, 0L, 131071L);
            if (header == null) {
                return;
            }
            if (skipStartMs > 2_000L) {
                ClipByteRangeParser.ClipFetchPlan plan = ClipByteRangeParser.planMp4SidxRange(
                        header, -1L, skipStartMs, skipStartMs + 12_000L);
                if (plan != null && !Thread.currentThread().isInterrupted()) {
                    long start = plan.mediaStartByte();
                    long end = Math.min(plan.mediaEndInclusive(), start + PREWARM_RANGE_BYTES - 1L);
                    fetchSlice(url, ua, start, end);
                    return;
                }
            }
            // No skipped intro: header+first ~384KB warms TLS socket, CDN edge, and init box.
            fetchSlice(url, ua, 131072L, 131072L + PREWARM_RANGE_BYTES - 1L);
        } catch (Exception ignored) {
        }
    }

    @Nullable
    private static byte[] fetchSlice(String streamUrl, String ua, long start, long end) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(streamUrl).openConnection();
            conn.setConnectTimeout(6_000);
            conn.setReadTimeout(8_000);
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                return null;
            }
            int len = (int) Math.min(262144L, end - start + 1L);
            byte[] buf = new byte[len];
            int total = 0;
            try (InputStream in = conn.getInputStream()) {
                while (total < len && !Thread.currentThread().isInterrupted()) {
                    int r = in.read(buf, total, len - total);
                    if (r < 0) break;
                    total += r;
                }
            }
            if (total == buf.length) return buf;
            byte[] trim = new byte[total];
            System.arraycopy(buf, 0, trim, 0, total);
            return trim;
        } catch (Exception ex) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
