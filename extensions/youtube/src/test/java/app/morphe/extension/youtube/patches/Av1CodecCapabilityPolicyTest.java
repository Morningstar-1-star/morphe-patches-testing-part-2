/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class Av1CodecCapabilityPolicyTest {

    @Test
    public void hardwareDecoderWithout4kSupportFallsBackFromAv1() {
        // Hybrid/low-profile HW decoder (e.g. only 1080p30) should not be treated as 4K AV1 capable.
        assertFalse(Av1CodecCapabilityPolicy.isDecoderCapable(true, false, false));
    }

    @Test
    public void softwareOnlyAv1DecoderIsRejected() {
        assertFalse(Av1CodecCapabilityPolicy.isDecoderCapable(true, true, true));
        assertFalse(Av1CodecCapabilityPolicy.isDecoderCapable(false, false, true));
    }

    @Test
    public void dedicatedHardware4kAv1DecoderIsAccepted() {
        assertTrue(Av1CodecCapabilityPolicy.isDecoderCapable(true, false, true));
    }
}
