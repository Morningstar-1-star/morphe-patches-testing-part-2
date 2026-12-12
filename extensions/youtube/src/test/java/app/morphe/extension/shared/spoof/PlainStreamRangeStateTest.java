/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.spoof;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlainStreamRangeStateTest {

    @Test
    public void priorityDataSourceFlagClearsOnExitAndExpiresAfterTimeout() {
        PlainStreamRangeState state = new PlainStreamRangeState();

        state.markPriorityDataSourceOpen(1_000L);
        assertTrue(state.consumePriorityDataSourceOpen(1_050L));
        // Second consume on same thread must be false.
        assertFalse(state.consumePriorityDataSourceOpen(1_051L));

        // Explicit exit clears any pending mark if open() threw before build().
        state.markPriorityDataSourceOpen(2_000L);
        state.clearPriorityDataSourceOpen();
        assertFalse(state.consumePriorityDataSourceOpen(2_010L));

        // Uncaught path after TTL also expires automatically so later reads never break.
        state.markPriorityDataSourceOpen(3_000L);
        assertFalse(state.consumePriorityDataSourceOpen(
                3_000L + PlainStreamRangeState.PRIORITY_OPEN_TTL_MS + 1L));
    }

    @Test
    public void deferredRangeExhaustionOnlyThrowsOnSubsequentReadOfSameDataSource() {
        PlainStreamRangeState state = new PlainStreamRangeState();
        Object dsA = new Object();
        Object dsB = new Object();

        // Final chunk of range still returns its bytesRead; DataSource A is queued for next read.
        state.markDataSourceLimited(dsA);
        state.markLimitedRangeExhausted(dsA);
        assertFalse(state.consumeLimitedRangeExhausted(dsB));
        assertFalse(state.consumeDataSourceLimited(dsB));
        assertTrue(state.consumeLimitedRangeExhausted(dsA));
        assertTrue(state.consumeDataSourceLimited(dsA));
        // Consumed cleanly so reopening/reusing does not loop.
        assertFalse(state.consumeLimitedRangeExhausted(dsA));
        assertFalse(state.consumeDataSourceLimited(dsA));
    }
}
