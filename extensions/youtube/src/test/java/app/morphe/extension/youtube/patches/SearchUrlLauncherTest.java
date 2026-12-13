package app.morphe.extension.youtube.patches;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SearchUrlLauncherTest {

    @Test
    public void parsesStandardWatchUrlWithCompoundTimestamp() {
        SearchUrlLauncher.ParsedLink link = SearchUrlLauncher.parseYouTubeUrl(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1h2m3s&list=PL12345"
        );
        assertNotNull(link);
        assertEquals("dQw4w9WgXcQ", link.videoId);
        assertEquals(3723L, link.startTimeSeconds);
        assertEquals("PL12345", link.playlistId);
        assertFalse(link.isShort);
    }

    @Test
    public void parsesShortYoutuBeUrlWithSecondsAndShareText() {
        SearchUrlLauncher.ParsedLink link = SearchUrlLauncher.parseYouTubeUrl(
                "Check this out https://youtu.be/9bZkp7q19f0?si=abc&t=135."
        );
        assertNotNull(link);
        assertEquals("9bZkp7q19f0", link.videoId);
        assertEquals(135L, link.startTimeSeconds);
        assertFalse(link.isShort);
    }

    @Test
    public void parsesMobileShortsLiveAndEmbedUrls() {
        SearchUrlLauncher.ParsedLink shorts = SearchUrlLauncher.parseYouTubeUrl(
                "https://m.youtube.com/shorts/abcdefghijk?feature=share"
        );
        assertNotNull(shorts);
        assertEquals("abcdefghijk", shorts.videoId);
        assertTrue(shorts.isShort);
        assertEquals(0L, shorts.startTimeSeconds);

        SearchUrlLauncher.ParsedLink live = SearchUrlLauncher.parseYouTubeUrl(
                "youtube.com/live/1234567890A?start=42"
        );
        assertNotNull(live);
        assertEquals("1234567890A", live.videoId);
        assertEquals(42L, live.startTimeSeconds);
        assertFalse(live.isShort);

        SearchUrlLauncher.ParsedLink embed = SearchUrlLauncher.parseYouTubeUrl(
                "https://www.youtube-nocookie.com/embed/A1B2C3D4E5F#t=2:15"
        );
        assertNotNull(embed);
        assertEquals("A1B2C3D4E5F", embed.videoId);
        assertEquals(135L, embed.startTimeSeconds);
    }

    @Test
    public void ignoresNormalSearchQueries() {
        assertNull(SearchUrlLauncher.parseYouTubeUrl("lofi hip hop beats to study to"));
        assertNull(SearchUrlLauncher.parseYouTubeUrl("youtube.com/results?search_query=music"));
        assertNull(SearchUrlLauncher.parseYouTubeUrl("https://example.com/watch?v=dQw4w9WgXcQ"));
    }

    @Test
    public void formatsTimestampsCleanly() {
        assertEquals("1:30", SearchUrlLauncher.formatTimestamp(90L));
        assertEquals("1:02:05", SearchUrlLauncher.formatTimestamp(3725L));
    }
}
