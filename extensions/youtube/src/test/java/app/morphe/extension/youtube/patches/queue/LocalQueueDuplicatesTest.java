/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.queue;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import app.morphe.extension.youtube.patches.LocalQueuePatch;

public class LocalQueueDuplicatesTest {

    @Test
    public void distinctInstancesPreserveDuplicatesInLocalItems() {
        LocalQueuePatch.Item first = new LocalQueuePatch.Item("dQw4w9WgXcQ", "Title", "Author");
        LocalQueuePatch.Item duplicate = new LocalQueuePatch.Item("dQw4w9WgXcQ", "Title", "Author");

        assertNotEquals(first.instanceId, duplicate.instanceId);
        assertEquals(first.videoId, duplicate.videoId);
    }

    @Test
    public void playlistQueueAllowsIntentionalDuplicatesWithIndependentRemoval() {
        PlaylistQueue q = new PlaylistQueue("vidAAAAAAAA", "Track A")
                .playLast("vidBBBBBBBB")
                .playLast("vidAAAAAAAA")
                .playLast("vidCCCCCCCC");

        assertEquals(4, q.entries().size());
        assertEquals(0, q.selectedIndex());
        assertEquals("vidAAAAAAAA", q.entries().get(0).videoId());
        assertEquals("vidAAAAAAAA", q.entries().get(2).videoId());

        // Removing the second duplicate at index 2 keeps index 0 playing intact.
        PlaylistQueue removed = q.remove(2);
        assertEquals(3, removed.entries().size());
        assertEquals(List.of("vidAAAAAAAA", "vidBBBBBBBB", "vidCCCCCCCC"),
                removed.entries().stream().map(PlaylistQueue.Entry::videoId).toList());
        assertTrue(removed.entries().get(0).videoId().equals("vidAAAAAAAA"));
    }
}
