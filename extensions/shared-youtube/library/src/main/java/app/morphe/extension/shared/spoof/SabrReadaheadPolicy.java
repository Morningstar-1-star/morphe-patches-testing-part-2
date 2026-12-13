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
 * resolutions or playing inline feed previews does not sum stale video bitrates and halve readahead.
 */
public final class SabrReadaheadPolicy {

    public static final long MIN_READAHEAD_MS = 20_000L;
    public static final long MAX_READAHEAD_MS = 120_000L;
    public static final long FORMAT_EXPIRATION_MS = 30_000L;
    private static final double BITRATE_DECAY = 0.9;
    /** Formats at or below ~512 kbps (64 B/ms) are treated as audio streams. */
    private static final double AUDIO_THRESHOLD_BYTES_PER_MS = 64.0;

    private static final class FormatSample {
        double bytesPerMs;
        long receivedTimeMs;
    }

    private final long maxBufferedBytes;
    private final Map<Integer, FormatSample> samples = new HashMap<>();
    private int lastVideoItag = -1;
    private long lastVideoReceivedMs = Long.MIN_VALUE;

    public SabrReadaheadPolicy(long maxHeapBytes) {
        this.maxBufferedBytes = maxBufferedBytesForHeap(maxHeapBytes);
    }

    public static long maxBufferedBytesForHeap(long maxHeapBytes) {
        return Math.min(128L * 1024 * 1024, Math.max(32L * 1024 * 1024, maxHeapBytes / 4));
    }

    public synchronized void recordFormatBitrate(int itag, double bytesPerMs, long nowMs) {
        if (bytesPerMs <= 0) {
            return;
        }
        FormatSample sample = samples.get(itag);
        if (sample == null) {
            sample = new FormatSample();
            samples.put(itag, sample);
        }
        sample.bytesPerMs = Math.max(bytesPerMs, sample.bytesPerMs * BITRATE_DECAY);
        sample.receivedTimeMs = nowMs;

        if (bytesPerMs > AUDIO_THRESHOLD_BYTES_PER_MS) {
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
            if (sample.bytesPerMs <= AUDIO_THRESHOLD_BYTES_PER_MS) {
                audioBytesPerMs = Math.max(audioBytesPerMs, sample.bytesPerMs);
            } else if (entry.getKey() == lastVideoItag) {
                activeVideoBytesPerMs = sample.bytesPerMs;
            }
        }

        // If the most recent video expired before other non-expired video formats, fall back to max active video.
        if (activeVideoBytesPerMs <= 0.0) {
            for (FormatSample sample : samples.values()) {
                if (sample.bytesPerMs > AUDIO_THRESHOLD_BYTES_PER_MS) {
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
