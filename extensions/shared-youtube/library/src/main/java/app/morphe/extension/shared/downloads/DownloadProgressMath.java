/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import java.util.Locale;

/**
 * Pure formatting and HTTP byte-range calculation utilities for downloads.
 */
public final class DownloadProgressMath {

    private DownloadProgressMath() {
    }

    /**
     * Computes inclusive HTTP Range end offset for the chunk starting at {@code offset}.
     *
     * @param offset     Current byte offset (0-based).
     * @param totalBytes Total stream size if known (&gt; 0), or &lt;= 0 if unknown.
     * @param chunkSize  Maximum bytes to request per HTTP range request.
     * @return Inclusive end byte offset ({@code >= offset}).
     */
    public static long nextChunkEnd(long offset, long totalBytes, long chunkSize) {
        long safeOffset = Math.max(0L, offset);
        long safeChunk = Math.max(1L, chunkSize);
        long candidate = safeOffset + safeChunk - 1L;
        if (totalBytes > 0L) {
            return Math.min(candidate, totalBytes - 1L);
        }
        return candidate;
    }

    /**
     * Returns percentage clamped to [0, 100]. Returns 0 when totalBytes is unknown.
     */
    public static int progressPercent(long downloadedBytes, long totalBytes) {
        if (totalBytes <= 0L || downloadedBytes <= 0L) {
            return 0;
        }
        if (downloadedBytes >= totalBytes) {
            return 100;
        }
        return (int) Math.min(100L, (downloadedBytes * 100L) / totalBytes);
    }

    /**
     * Returns remaining bytes (&gt;= 0), or 0 when total is unknown/complete.
     */
    public static long remainingBytes(long downloadedBytes, long totalBytes) {
        if (totalBytes <= 0L) {
            return 0L;
        }
        return Math.max(0L, totalBytes - Math.max(0L, downloadedBytes));
    }

    /**
     * Computes ETA in seconds, or -1 if remaining bytes or speed are unknown.
     */
    public static long computeEtaSeconds(long remainingBytes, double bytesPerSec) {
        if (remainingBytes <= 0L || bytesPerSec <= 1.0) {
            return -1L;
        }
        return Math.round(remainingBytes / bytesPerSec);
    }

    /**
     * Formats byte size for human display (e.g., "0 B", "512 B", "2.5 MB").
     */
    public static String formatBytes(long bytes) {
        if (bytes <= 0L) {
            return "0 B";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.US, "%.1f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }

    /**
     * Formats transfer speed in bytes/sec (e.g., "4.0 MB/s", "500 KB/s").
     */
    public static String formatSpeed(double bytesPerSec) {
        if (bytesPerSec <= 0.0) {
            return "0 KB/s";
        }
        double kbPerSec = bytesPerSec / 1024.0;
        if (kbPerSec < 1024.0) {
            return String.format(Locale.US, "%.0f KB/s", kbPerSec);
        }
        double mbPerSec = kbPerSec / 1024.0;
        return String.format(Locale.US, "%.1f MB/s", mbPerSec);
    }

    /**
     * Formats ETA duration briefly (e.g., "45s", "3m 12s", "1h 5m").
     */
    public static String formatEta(long seconds) {
        if (seconds < 0L) {
            return "";
        }
        if (seconds < 60L) {
            return seconds + "s";
        }
        long minutes = seconds / 60L;
        long remSec = seconds % 60L;
        if (minutes < 60L) {
            return remSec > 0 ? minutes + "m " + remSec + "s" : minutes + "m";
        }
        long hours = minutes / 60L;
        long remMin = minutes % 60L;
        return hours + "h " + remMin + "m";
    }
}
