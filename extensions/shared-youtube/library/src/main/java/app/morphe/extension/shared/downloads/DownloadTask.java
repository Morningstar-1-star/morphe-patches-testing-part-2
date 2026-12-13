/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import androidx.annotation.Nullable;

/**
 * Snapshot representing one persisted download entry.
 */
public final class DownloadTask {

    public final String id;
    public final String videoId;
    public final String title;
    public final String channel;
    @Nullable
    public final String thumbnailUrl;
    public final String qualityLabel;
    public final boolean isAudioOnly;
    public final boolean isWebm;
    public final int videoItag;
    public final int audioItag;
    public final String extension;
    public final String mimeType;
    public final DownloadStatus status;
    public final long videoDownloadedBytes;
    public final long videoTotalBytes;
    public final long audioDownloadedBytes;
    public final long audioTotalBytes;
    public final double speedBytesPerSec;
    @Nullable
    public final String partVideoPath;
    @Nullable
    public final String partAudioPath;
    @Nullable
    public final String outputUriString;
    @Nullable
    public final String outputLocation;
    @Nullable
    public final String errorMessage;
    public final long clipStartMs;
    public final long clipEndMs;
    public final long createdAtMs;
    public final long updatedAtMs;

    public DownloadTask(
            String id,
            String videoId,
            String title,
            String channel,
            @Nullable String thumbnailUrl,
            String qualityLabel,
            boolean isAudioOnly,
            boolean isWebm,
            int videoItag,
            int audioItag,
            String extension,
            String mimeType,
            DownloadStatus status,
            long videoDownloadedBytes,
            long videoTotalBytes,
            long audioDownloadedBytes,
            long audioTotalBytes,
            double speedBytesPerSec,
            @Nullable String partVideoPath,
            @Nullable String partAudioPath,
            @Nullable String outputUriString,
            @Nullable String outputLocation,
            @Nullable String errorMessage,
            long createdAtMs,
            long updatedAtMs) {
        this(id, videoId, title, channel, thumbnailUrl, qualityLabel, isAudioOnly, isWebm,
                videoItag, audioItag, extension, mimeType, status, videoDownloadedBytes,
                videoTotalBytes, audioDownloadedBytes, audioTotalBytes, speedBytesPerSec,
                partVideoPath, partAudioPath, outputUriString, outputLocation, errorMessage,
                -1L, -1L, createdAtMs, updatedAtMs);
    }

    public DownloadTask(
            String id,
            String videoId,
            String title,
            String channel,
            @Nullable String thumbnailUrl,
            String qualityLabel,
            boolean isAudioOnly,
            boolean isWebm,
            int videoItag,
            int audioItag,
            String extension,
            String mimeType,
            DownloadStatus status,
            long videoDownloadedBytes,
            long videoTotalBytes,
            long audioDownloadedBytes,
            long audioTotalBytes,
            double speedBytesPerSec,
            @Nullable String partVideoPath,
            @Nullable String partAudioPath,
            @Nullable String outputUriString,
            @Nullable String outputLocation,
            @Nullable String errorMessage,
            long clipStartMs,
            long clipEndMs,
            long createdAtMs,
            long updatedAtMs) {
        this.id = id;
        this.videoId = videoId;
        this.title = title;
        this.channel = channel;
        this.thumbnailUrl = thumbnailUrl;
        this.qualityLabel = qualityLabel;
        this.isAudioOnly = isAudioOnly;
        this.isWebm = isWebm;
        this.videoItag = videoItag;
        this.audioItag = audioItag;
        this.extension = extension;
        this.mimeType = mimeType;
        this.status = status;
        this.videoDownloadedBytes = Math.max(0L, videoDownloadedBytes);
        this.videoTotalBytes = Math.max(0L, videoTotalBytes);
        this.audioDownloadedBytes = Math.max(0L, audioDownloadedBytes);
        this.audioTotalBytes = Math.max(0L, audioTotalBytes);
        this.speedBytesPerSec = Math.max(0.0, speedBytesPerSec);
        this.partVideoPath = partVideoPath;
        this.partAudioPath = partAudioPath;
        this.outputUriString = outputUriString;
        this.outputLocation = outputLocation;
        this.errorMessage = errorMessage;
        this.clipStartMs = clipStartMs;
        this.clipEndMs = clipEndMs;
        this.createdAtMs = createdAtMs;
        this.updatedAtMs = updatedAtMs;
    }

    public boolean hasClipRange() {
        return clipStartMs >= 0L && clipEndMs > clipStartMs;
    }

    public String getClipBadge() {
        return DownloadClipRange.formatBadge(clipStartMs, clipEndMs);
    }

    public long getDownloadedBytes() {
        return videoDownloadedBytes + audioDownloadedBytes;
    }

    public long getTotalBytes() {
        return videoTotalBytes + audioTotalBytes;
    }

    public int getProgressPercent() {
        if (status == DownloadStatus.COMPLETED) {
            return 100;
        }
        return DownloadProgressMath.progressPercent(getDownloadedBytes(), getTotalBytes());
    }

    public long getRemainingBytes() {
        if (status == DownloadStatus.COMPLETED) {
            return 0L;
        }
        return DownloadProgressMath.remainingBytes(getDownloadedBytes(), getTotalBytes());
    }

    public DownloadTask withProgress(long videoDown, long videoTot, long audioDown, long audioTot,
                                     double speedBps, long nowMs) {
        return new DownloadTask(
                id, videoId, title, channel, thumbnailUrl, qualityLabel,
                isAudioOnly, isWebm, videoItag, audioItag, extension, mimeType,
                status, videoDown, videoTot, audioDown, audioTot, speedBps,
                partVideoPath, partAudioPath, outputUriString, outputLocation, errorMessage,
                clipStartMs, clipEndMs, createdAtMs, nowMs
        );
    }

    public DownloadTask withStatus(DownloadStatus nextStatus, @Nullable String error, long nowMs) {
        double nextSpeed = nextStatus == DownloadStatus.DOWNLOADING ? speedBytesPerSec : 0.0;
        return new DownloadTask(
                id, videoId, title, channel, thumbnailUrl, qualityLabel,
                isAudioOnly, isWebm, videoItag, audioItag, extension, mimeType,
                nextStatus, videoDownloadedBytes, videoTotalBytes, audioDownloadedBytes, audioTotalBytes,
                nextSpeed, partVideoPath, partAudioPath, outputUriString, outputLocation, error,
                clipStartMs, clipEndMs, createdAtMs, nowMs
        );
    }

    public DownloadTask withCompleted(String uriString, String location, long nowMs) {
        long finalTotal = Math.max(getTotalBytes(), getDownloadedBytes());
        return new DownloadTask(
                id, videoId, title, channel, thumbnailUrl, qualityLabel,
                isAudioOnly, isWebm, videoItag, audioItag, extension, mimeType,
                DownloadStatus.COMPLETED, videoDownloadedBytes, Math.max(videoTotalBytes, videoDownloadedBytes),
                audioDownloadedBytes, finalTotal - Math.max(videoTotalBytes, videoDownloadedBytes),
                0.0, null, null, uriString, location, null, clipStartMs, clipEndMs, createdAtMs, nowMs
        );
    }
}
