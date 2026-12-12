/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.spoof;

import androidx.annotation.Nullable;

/**
 * Safe allocation policy for SABR control/header parts read in {@link SabrResponseReader}.
 */
public final class SabrPartBufferPolicy {

    /** 64 KiB cap covers extended SABR headers/policies without excessive allocation. */
    public static final int MAX_COPIED_PART_SIZE = 64 * 1024;

    private SabrPartBufferPolicy() {
    }

    /**
     * Allocates a buffer for a listened SABR control part, or returns {@code null}
     * instead of throwing when a part exceeds {@link #MAX_COPIED_PART_SIZE} or is invalid.
     */
    @Nullable
    public static byte[] allocateCopiedPart(long partRemaining) {
        if (partRemaining < 0 || partRemaining > MAX_COPIED_PART_SIZE) {
            return null;
        }
        return new byte[(int) partRemaining];
    }
}
