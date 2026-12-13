/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.utils.requests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import app.morphe.extension.youtube.patches.utils.requests.ReactionVideosRequest.ReactionVideo;

public class ReactionVideosRelevanceTest {

    @Test
    public void keepsTrueCreatorReactionsAndFiltersUnrelatedResultsAndSelfChannel() {
        List<ReactionVideo> raw = List.of(
                new ReactionVideo("self1111111", "Official Trailer Reaction Breakdown", "Warner Bros", "", "2:30", "1M", 0),
                new ReactionVideo("good1111111", "Dune Part Two Trailer REACTION!! First Time Watching", "blindWave", "", "12:10", "120K", 0),
                new ReactionVideo("good2222222", "Dune Part Two Official Trailer Reacts", "Tyrone Magnus", "", "8:05", "95K", 0),
                new ReactionVideo("spam3333333", "Cooking Desert Recipe at Home", "Chef John", "", "9:00", "50K", 0)
        );

        List<ReactionVideo> ranked = ReactionVideosRequest.filterAndRank(
                "orig0000000", "Warner Bros", "Dune Part Two Official Trailer", raw);

        assertEquals(2, ranked.size());
        assertEquals("good1111111", ranked.get(0).videoId);
        assertEquals("good2222222", ranked.get(1).videoId);
        assertTrue(ranked.get(0).relevanceScore >= ranked.get(1).relevanceScore);
    }
}
