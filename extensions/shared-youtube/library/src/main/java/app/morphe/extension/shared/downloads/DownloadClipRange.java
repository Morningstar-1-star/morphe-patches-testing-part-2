/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * Pure clip time-range parser, validator, formatter, and proportionate byte estimator.
 */
public final class DownloadClipRange {

    private DownloadClipRange() {
    }

    /**
     * Parses time strings such as {@code "90"}, {@code "1:30"}, or {@code "01:02:03"} into milliseconds.
     * Returns {@code -1L} when blank or invalid.
     */
    public static long parseTimeToMs(@Nullable String raw) {
        if (raw == null) {
            return -1L;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return -1L;
        }
        String[] parts = text.split(":", -1);
        if (parts.length > 3) {
            return -1L;
        }
        try {
            long totalSeconds;
            if (parts.length == 1) {
                double sec = Double.parseDouble(parts[0]);
                if (sec < 0 || Double.isNaN(sec) || Double.isInfinite(sec)) {
                    return -1L;
                }
                return Math.round(sec * 1000.0);
            } else if (parts.length == 2) {
                long mins = Long.parseLong(parts[0]);
                double secs = Double.parseDouble(parts[1]);
                if (mins < 0 || secs < 0 || secs >= 60.0 || Double.isNaN(secs)) {
                    return -1L;
                }
                totalSeconds = mins * 60L;
                return totalSeconds * 1000L + Math.round(secs * 1000.0);
            } else {
                long hours = Long.parseLong(parts[0]);
                long mins = Long.parseLong(parts[1]);
                double secs = Double.parseDouble(parts[2]);
                if (hours < 0 || mins < 0 || mins >= 60 || secs < 0 || secs >= 60.0 || Double.isNaN(secs)) {
                    return -1L;
                }
                return ((hours * 3600L) + (mins * 60L)) * 1000L + Math.round(secs * 1000.0);
            }
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    /**
     * Validates and clamps a requested {@code [startMs, endMs]} interval against {@code durationMs}
     * (when known &gt; 0). Returns {@code null} if the range is invalid or zero/negative length.
     */
    @Nullable
    public static long[] normalizeRange(long startMs, long endMs, long durationMs) {
        if (startMs < 0L || endMs <= startMs) {
            return null;
        }
        long clampedEnd = durationMs > 0L ? Math.min(endMs, durationMs) : endMs;
        if (clampedEnd <= startMs) {
            return null;
        }
        return new long[]{startMs, clampedEnd};
    }

    public static String formatMs(long ms) {
        if (ms < 0L) {
            return "0:00";
        }
        long totalSec = ms / 1000L;
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        }
        return String.format(Locale.US, "%d:%02d", mins, secs);
    }

    public static String formatBadge(long clipStartMs, long clipEndMs) {
        if (clipStartMs < 0L || clipEndMs <= clipStartMs) {
            return "";
        }
        return "Clip " + formatMs(clipStartMs) + "–" + formatMs(clipEndMs);
    }

    public static long estimateClipBytes(long fullBytes, long durationMs, long clipStartMs, long clipEndMs) {
        if (fullBytes <= 0L || durationMs <= 0L || clipStartMs < 0L || clipEndMs <= clipStartMs) {
            return fullBytes;
        }
        long clipLen = Math.min(durationMs, clipEndMs - clipStartMs);
        double ratio = Math.max(0.02, Math.min(1.0, (double) clipLen / (double) durationMs));
        return Math.max(1024L, Math.round(fullBytes * ratio));
    }
}
