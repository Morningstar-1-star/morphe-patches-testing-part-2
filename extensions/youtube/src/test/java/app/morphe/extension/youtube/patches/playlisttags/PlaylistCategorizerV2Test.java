/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;

public class PlaylistCategorizerV2Test {

    @Test
    public void lowersOtherBucketAcrossRealWorldIndianAndGlobalVideos() {
        String[][] cases = {
                {"DIAMOND JEWELLERY! | FULL MOVIE | Taarak Mehta Ka Ooltah Chashmah", "Taarak Mehta Ka Ooltah Chashmah", PlaylistCategorizer.CAT_MOVIES},
                {"Which Horror Villains Could Survive Blade?", "Movie Critics Club", PlaylistCategorizer.CAT_MOVIES_HORROR},
                {"How & Why CIA Helped Pakistan Against India & Israel?", "Dr. Moeed Pirzada", PlaylistCategorizer.CAT_GEOPOLITICS},
                {"The Fallout TV Series Trailer Breakdown", "New Rockstars", PlaylistCategorizer.CAT_TV_SERIES_TRAILERS},
                {"100% Walkthrough Boss Guide - Dark Souls", "FightinCowboy", PlaylistCategorizer.CAT_WALKTHROUGHS},
                {"Before You Buy: Honest Game Review after 100 hours", "IGN", PlaylistCategorizer.CAT_GAME_REVIEWS},
                {"2026 Porsche GT3 RS Top Speed Test Drive", "Carwow", PlaylistCategorizer.CAT_AUTO},
                {"Hydrated Hypertrophy Push Workout Routine", "Jeff Nippard", PlaylistCategorizer.CAT_FITNESS},
                {"Hyderabadi Dum Biryani Recipe Street Food", "Your Food Lab", PlaylistCategorizer.CAT_FOOD},
                {"[Private video]", "", PlaylistCategorizer.CAT_UNAVAILABLE}
        };

        for (String[] row : cases) {
            assertEquals(row[2], PlaylistCategorizer.categorizeVideo(row[0], row[1]));
        }
    }

    @Test
    public void expandableMoviesGroupMatchesNewMovieSubgenres() {
        assertTrue(PlaylistCategorizer.matchesFilter(
                "group:Movies", PlaylistCategorizer.CAT_MOVIES_HORROR,
                Collections.emptyList(), Collections.emptySet()));
        assertTrue(PlaylistCategorizer.matchesFilter(
                "group:Trailers", PlaylistCategorizer.CAT_TV_SERIES_TRAILERS,
                Collections.emptyList(), Collections.emptySet()));
    }
}
