/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FeedVideoCardsGatingTest {

    @Test
    public void portraitFeedSkipsVideoCardProcessingWhenOnlyLandscapeMenuIsEnabled() {
        assertFalse(FeedVideoCardsGating.shouldProcessVideoCards(false, true, false));
        assertFalse(FeedVideoCardsGating.shouldHookComponentLayout(false, false, true, false));
    }

    @Test
    public void fullscreenPlayerEnablesVideoCardProcessingWhenLandscapeMenuIsEnabled() {
        assertTrue(FeedVideoCardsGating.shouldProcessVideoCards(false, true, true));
        assertTrue(FeedVideoCardsGating.shouldHookComponentLayout(false, false, true, true));
    }

    @Test
    public void postFeaturesAloneHookLayoutWithoutProcessingVideoCards() {
        assertFalse(FeedVideoCardsGating.shouldProcessVideoCards(false, false, false));
        assertTrue(FeedVideoCardsGating.shouldHookComponentLayout(false, true, false, false));
    }

    @Test
    public void feedCardOverlaysAlwaysProcessRegardlessOfPlayerState() {
        assertTrue(FeedVideoCardsGating.shouldProcessVideoCards(true, false, false));
        assertTrue(FeedVideoCardsGating.shouldHookComponentLayout(true, false, false, false));
    }
}
