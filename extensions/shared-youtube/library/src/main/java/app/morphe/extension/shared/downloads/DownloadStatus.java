/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

/**
 * Lifecycle states of a background in-app download task.
 */
public enum DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    MUXING,
    COMPLETED,
    FAILED,
    CANCELED;

    public boolean isTerminal() {
        return this == COMPLETED || this == CANCELED;
    }

    public boolean isActive() {
        return this == QUEUED || this == DOWNLOADING || this == MUXING;
    }

    public boolean canPause() {
        return this == QUEUED || this == DOWNLOADING;
    }

    public boolean canResume() {
        return this == PAUSED;
    }

    public boolean canRetry() {
        return this == FAILED || this == CANCELED;
    }

    public boolean canCancel() {
        return this == QUEUED || this == DOWNLOADING || this == PAUSED;
    }

    /**
     * Validates legal state transitions for a download task.
     */
    public boolean canTransitionTo(DownloadStatus next) {
        if (next == null || next == this) {
            return next == this;
        }
        return switch (this) {
            case QUEUED -> next == DOWNLOADING || next == PAUSED || next == FAILED || next == CANCELED;
            case DOWNLOADING -> next == QUEUED || next == PAUSED || next == MUXING
                    || next == COMPLETED || next == FAILED || next == CANCELED;
            case PAUSED -> next == QUEUED || next == DOWNLOADING || next == FAILED || next == CANCELED;
            case MUXING -> next == COMPLETED || next == FAILED || next == PAUSED || next == CANCELED;
            case FAILED -> next == QUEUED || next == CANCELED;
            case COMPLETED -> false;
            case CANCELED -> next == QUEUED;
        };
    }
}
