/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.components;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public class WatchedAndDedupFilterTest {

    @Test
    public void deduplicatesDuplicateCardsWhilePreservingSameComponentPathRebind() {
        Map<String, String> cache = new LinkedHashMap<>();

        // First slot renders normally.
        assertFalse(WatchedAndDedupFilter.isDuplicateOccurrence(cache, "abc12345678", "home_video_with_context.e|0"));
        // Scrolling back / Litho re-evaluating the exact same slot is kept.
        assertFalse(WatchedAndDedupFilter.isDuplicateOccurrence(cache, "abc12345678", "home_video_with_context.e|0"));
        // Duplicate card appearing later in the same feed at another path is suppressed.
        assertTrue(WatchedAndDedupFilter.isDuplicateOccurrence(cache, "abc12345678", "home_video_with_context.e|9"));
    }
}
