/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class PlaylistCategorizerTest {

    @Test
    public void classifiesUserRequestedCategoriesAccurately() {
        assertEquals(PlaylistCategorizer.CAT_GAME_TRAILERS,
                PlaylistCategorizer.categorizeVideo("GTA 6 Official Reveal Trailer", "Rockstar Games"));
        assertEquals(PlaylistCategorizer.CAT_GAME_TRAILERS,
                PlaylistCategorizer.categorizeVideo("PlayStation State of Play Showcase - World Premiere Trailer", "IGN"));

        assertEquals(PlaylistCategorizer.CAT_MOVIES,
                PlaylistCategorizer.categorizeVideo("Dune Part Two Official Movie Trailer", "Warner Bros. Pictures"));

        assertEquals(PlaylistCategorizer.CAT_GAMEPLAY,
                PlaylistCategorizer.categorizeVideo("Elden Ring Final Boss Fight No Damage Gameplay Walkthrough", "Fextralife"));

        assertEquals(PlaylistCategorizer.CAT_GAMES,
                PlaylistCategorizer.categorizeVideo("Top 10 Upcoming Indie Games on Steam", "gameranx"));

        assertEquals(PlaylistCategorizer.CAT_FUNNY,
                PlaylistCategorizer.categorizeVideo("Try Not To Laugh Comedy Standup Memes", "Samay Raina"));

        assertEquals(PlaylistCategorizer.CAT_GEOPOLITICS,
                PlaylistCategorizer.categorizeVideo("NATO Sanctions and Red Sea Foreign Policy Explained", "Firstpost"));

        assertEquals(PlaylistCategorizer.CAT_POLITICS,
                PlaylistCategorizer.categorizeVideo("Lok Sabha Election Manifesto Debate in Parliament", "Nitish Rajput"));

        assertEquals(PlaylistCategorizer.CAT_NEWS,
                PlaylistCategorizer.categorizeVideo("Breaking News Headlines Today Press Conference", "Reuters"));

        assertEquals(PlaylistCategorizer.CAT_TECH,
                PlaylistCategorizer.categorizeVideo("Linux Kernel vs Python AI Coding Benchmark", "Fireship"));

        assertEquals(PlaylistCategorizer.CAT_SPORTS,
                PlaylistCategorizer.categorizeVideo("IPL Cricket Match Highlights Final Over", "Star Sports"));
    }

    @Test
    public void avoidsSubstringFalsePositives() {
        assertNotEquals(PlaylistCategorizer.CAT_GEOPOLITICS,
                PlaylistCategorizer.categorizeVideo("George Visits a Small Village Bakery", "Daily Stories"));
        assertEquals(PlaylistCategorizer.CATEGORY_OTHER,
                PlaylistCategorizer.categorizeVideo("We Need To Talk About Today", "RandomVlog"));
    }

    @Test
    public void infersChannelMajorityCategory() {
        Map<String, Map<String, Integer>> counts = new HashMap<>();

        Map<String, Integer> techChannel = new HashMap<>();
        techChannel.put(PlaylistCategorizer.CAT_TECH, 8);
        techChannel.put(PlaylistCategorizer.CAT_EDUCATION, 2);
        counts.put("UCtech123", techChannel);

        Map<String, Integer> splitChannel = new HashMap<>();
        splitChannel.put(PlaylistCategorizer.CAT_NEWS, 2);
        splitChannel.put(PlaylistCategorizer.CAT_POLITICS, 2);
        splitChannel.put(PlaylistCategorizer.CAT_GEOPOLITICS, 2);
        counts.put("UCsplit456", splitChannel);

        Map<String, String> inferred = PlaylistCategorizer.inferChannelCategories(counts);
        assertEquals(PlaylistCategorizer.CAT_TECH, inferred.get("UCtech123"));
        assertNull(inferred.get("UCsplit456"));
    }

    @Test
    public void categorizesFiveThousandVideosQuickly() {
        long startNs = System.nanoTime();
        String[] sampleTitles = {
                "GTA 6 Official Trailer Analysis",
                "Elden Ring Gameplay Part 1",
                "Linux AI Coding Tutorial Python",
                "Geopolitics World Affairs Update",
                "Funny Comedy Standup Memes"
        };
        int classified = 0;
        for (int i = 0; i < 5000; i++) {
            String cat = PlaylistCategorizer.categorizeVideo(sampleTitles[i % sampleTitles.length] + " #" + i, "Creator");
            if (!PlaylistCategorizer.CATEGORY_OTHER.equals(cat)) {
                classified++;
            }
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertEquals(5000, classified);
        assertTrue("Expected < 1500ms for 5,000 videos, took " + elapsedMs + "ms", elapsedMs < 1500);
    }
}
