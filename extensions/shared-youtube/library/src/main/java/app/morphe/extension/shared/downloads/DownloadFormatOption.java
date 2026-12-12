/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import androidx.annotation.Nullable;

/**
 * Immutable representation of a resolved downloadable video/audio stream pairing.
 */
public final class DownloadFormatOption {

    public final int videoItag;
    public final int audioItag;
    public final int height;
    public final int fps;
    public final boolean isAudioOnly;
    public final boolean isWebm;
    public final String label;
    public final String extension;
    public final String mimeType;
    public final long videoBytes;
    public final long audioBytes;
    public final long estimatedBytes;
    @Nullable
    public final String videoUrl;
    @Nullable
    public final String audioUrl;
    public final String userAgent;

    public DownloadFormatOption(
            int videoItag,
            int audioItag,
            int height,
            int fps,
            boolean isAudioOnly,
            boolean isWebm,
            String label,
            String extension,
            String mimeType,
            long videoBytes,
            long audioBytes,
            @Nullable String videoUrl,
            @Nullable String audioUrl,
            String userAgent) {
        this.videoItag = videoItag;
        this.audioItag = audioItag;
        this.height = height;
        this.fps = fps;
        this.isAudioOnly = isAudioOnly;
        this.isWebm = isWebm;
        this.label = label;
        this.extension = extension;
        this.mimeType = mimeType;
        this.videoBytes = Math.max(0L, videoBytes);
        this.audioBytes = Math.max(0L, audioBytes);
        this.estimatedBytes = this.videoBytes + this.audioBytes;
        this.videoUrl = videoUrl;
        this.audioUrl = audioUrl;
        this.userAgent = userAgent;
    }
}
