/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import androidx.annotation.Nullable;

/**
 * Evaluates whether a device AV1 decoder is genuinely hardware-backed for 4K playback.
 */
public final class Av1CodecCapabilityPolicy {

    private Av1CodecCapabilityPolicy() {
    }

    public static boolean isDecoderCapable(
            boolean isHardwareAccelerated,
            boolean isSoftwareOnly,
            boolean supports4k30) {
        return isHardwareAccelerated && !isSoftwareOnly && supports4k30;
    }

    public static boolean isLikelySoftwareCodecName(@Nullable String codecName) {
        if (codecName == null) {
            return false;
        }
        return codecName.startsWith("c2.android.")
                || codecName.startsWith("OMX.google.")
                || codecName.contains(".sw.");
    }
}
