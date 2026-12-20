/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.spoof;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SabrReadaheadPolicyTest {

    @Test
    public void switchingVideoFormatsDoesNotSumHistoricalVideoBitrates() {
        SabrReadaheadPolicy policy = new SabrReadaheadPolicy(512L * 1024 * 1024);

        // Inline 360p preview + previous 1080p stream + current 2160p stream (30 Mbps) + audio (160 kbps).
        policy.recordFormatBitrate(18, 125.0, 1_000L);
        policy.recordFormatBitrate(248, 750.0, 2_000L);
        policy.recordFormatBitrate(315, 3_750.0, 3_000L);
        policy.recordFormatBitrate(251, 20.0, 3_100L);

        // Active stream bandwidth is 3750 + 20 = 3770 B/ms, NOT 125 + 750 + 3750 + 20 = 4645 B/ms.
        long limitMs = policy.getReadaheadLimitMs(3_200L);
        long budgetBytes = SabrReadaheadPolicy.maxBufferedBytesForHeap(512L * 1024 * 1024);
        long expectedMs = Math.max(SabrReadaheadPolicy.MIN_READAHEAD_MS, Math.round(budgetBytes / 3_770.0));

        assertEquals(expectedMs, limitMs);
        assertTrue("Expected 4K readahead >= 20000ms, got " + limitMs, limitMs >= 20_000L);
    }

    @Test
    public void extremeBitrateClampsToMinimumTwentySeconds() {
        SabrReadaheadPolicy policy = new SabrReadaheadPolicy(256L * 1024 * 1024);

        // Even an abnormally huge bitrate burst must never drop below 20_000ms.
        policy.recordFormatBitrate(315, 10_000.0, 5_000L);
        assertEquals(SabrReadaheadPolicy.MIN_READAHEAD_MS, policy.getReadaheadLimitMs(5_500L));
        assertTrue(SabrReadaheadPolicy.MIN_READAHEAD_MS >= 20_000L);
    }

    @Test
    public void lowBitrateClampsToMaximumTwoMinutes() {
        SabrReadaheadPolicy policy = new SabrReadaheadPolicy(512L * 1024 * 1024);

        policy.recordFormatBitrate(251, 16.0, 1_000L);
        assertEquals(SabrReadaheadPolicy.MAX_READAHEAD_MS, policy.getReadaheadLimitMs(2_000L));
    }

    @Test
    public void expiredSamplesAreEvicted() {
        SabrReadaheadPolicy policy = new SabrReadaheadPolicy(512L * 1024 * 1024);

        policy.recordFormatBitrate(315, 5_000.0, 1_000L);
        assertEquals(SabrReadaheadPolicy.MAX_READAHEAD_MS,
                policy.getReadaheadLimitMs(1_000L + SabrReadaheadPolicy.FORMAT_EXPIRATION_MS + 1L));
    }
}
