/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.utils;

/**
 * Pure policy gate deciding when {@link FeedVideoCardsPatch} should parse Litho elements
 * and scan feed {@code ComponentHost} trees.
 */
public final class FeedVideoCardsGating {

    private FeedVideoCardsGating() {
    }

    /**
     * Returns whether feed video element parsing and root card resolution should run.
     */
    public static boolean shouldProcessVideoCards(
            boolean alwaysVideoCards,
            boolean landscapeMenuEnabled,
            boolean isMaximizedOrFullscreenPlayer) {
        return alwaysVideoCards || (landscapeMenuEnabled && isMaximizedOrFullscreenPlayer);
    }

    /**
     * Returns whether {@code ComponentHost} layout callbacks need to schedule a card pass.
     */
    public static boolean shouldHookComponentLayout(
            boolean alwaysVideoCards,
            boolean postCardsEnabled,
            boolean landscapeMenuEnabled,
            boolean isMaximizedOrFullscreenPlayer) {
        return alwaysVideoCards || postCardsEnabled || (landscapeMenuEnabled && isMaximizedOrFullscreenPlayer);
    }
}
