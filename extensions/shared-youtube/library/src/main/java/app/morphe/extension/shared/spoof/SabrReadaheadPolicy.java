/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.spoof;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Pure-Java bitrate and readahead budget policy used by {@link SabrReadaheadLimit}.
 * <p>
 * Tracks audio formats separately from the most recently active video format so switching
 * resolutions, static low-bitrate scenes, or transient keyframe spikes do not starve readahead.
 */
public final class SabrReadaheadPolicy {

    public static final long MIN_READAHEAD_MS = 40_000L;
    public static final long MAX_READAHEAD_MS = 120_000L;
    public static final long FORMAT_EXPIRATION_MS = 30_000L;
    /** Smooths keyframe bursts instead of sticking on peak segment bitrate for 30+ seconds. */
    private static final double BITRATE_EMA_ALPHA = 0.35;
    /** Fallback threshold (~512 kbps) for unknown itags when classifying audio vs video. */
    private static final double AUDIO_THRESHOLD_BYTES_PER_MS = 64.0;

    private static final class FormatSample {
        double bytesPerMs;
        long receivedTimeMs;
        boolean audio;
    }

    private final long maxBufferedBytes;
    private final Map<Integer, FormatSample> samples = new HashMap<>();
    private int lastVideoItag = -1;
    private long lastVideoReceivedMs = Long.MIN_VALUE;

    public SabrReadaheadPolicy(long maxHeapBytes) {
        this.maxBufferedBytes = maxBufferedBytesForHeap(maxHeapBytes);
    }

    public static long maxBufferedBytesForHeap(long maxHeapBytes) {
        return Math.min(160L * 1024 * 1024, Math.max(64L * 1024 * 1024, maxHeapBytes / 4));
    }

    private static boolean isKnownAudioItag(int itag) {
        return switch (itag) {
            case 139, 140, 141, 171, 172, 249, 250, 251, 256, 258, 327, 328, 338, 599, 600 -> true;
            default -> false;
        };
    }

    private static boolean isKnownVideoItag(int itag) {
        return !isKnownAudioItag(itag) && (itag == 18 || (itag >= 133 && itag <= 138) || itag == 160 || itag >= 242);
    }

    public synchronized void recordFormatBitrate(int itag, double bytesPerMs, long nowMs) {
        if (bytesPerMs <= 0) {
            return;
        }
        final boolean isAudio = isKnownAudioItag(itag)
                || (!isKnownVideoItag(itag) && bytesPerMs <= AUDIO_THRESHOLD_BYTES_PER_MS);
        FormatSample sample = samples.get(itag);
        if (sample == null) {
            sample = new FormatSample();
            sample.bytesPerMs = bytesPerMs;
            sample.audio = isAudio;
            samples.put(itag, sample);
        } else {
            sample.bytesPerMs = sample.bytesPerMs * (1.0 - BITRATE_EMA_ALPHA) + bytesPerMs * BITRATE_EMA_ALPHA;
            sample.audio = isAudio;
        }
        sample.receivedTimeMs = nowMs;

        if (!isAudio) {
            lastVideoItag = itag;
            lastVideoReceivedMs = nowMs;
        }
    }

    public synchronized long getReadaheadLimitMs(long nowMs) {
        double audioBytesPerMs = 0.0;
        double activeVideoBytesPerMs = 0.0;

        Iterator<Map.Entry<Integer, FormatSample>> it = samples.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, FormatSample> entry = it.next();
            FormatSample sample = entry.getValue();
            if (nowMs - sample.receivedTimeMs > FORMAT_EXPIRATION_MS) {
                if (entry.getKey() == lastVideoItag) {
                    lastVideoItag = -1;
                }
                it.remove();
                continue;
            }
            if (sample.audio) {
                audioBytesPerMs = Math.max(audioBytesPerMs, sample.bytesPerMs);
            } else if (entry.getKey() == lastVideoItag) {
                activeVideoBytesPerMs = sample.bytesPerMs;
            }
        }

        // If the most recent video expired before other non-expired video formats, fall back to max active video.
        if (activeVideoBytesPerMs <= 0.0) {
            for (FormatSample sample : samples.values()) {
                if (!sample.audio) {
                    activeVideoBytesPerMs = Math.max(activeVideoBytesPerMs, sample.bytesPerMs);
                }
            }
        }

        final double totalBytesPerMs = activeVideoBytesPerMs + audioBytesPerMs;
        if (totalBytesPerMs <= 0.0) {
            return MAX_READAHEAD_MS;
        }
        final long readaheadMs = Math.round(maxBufferedBytes / totalBytesPerMs);
        return Math.max(MIN_READAHEAD_MS, Math.min(MAX_READAHEAD_MS, readaheadMs));
    }
}
