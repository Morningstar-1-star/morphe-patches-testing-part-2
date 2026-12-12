/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.commenttags;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex.CommentItem;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex.SessionSnapshot;

public class CommentTagsIndexTest {

    @Test
    public void deduplicatesAndUsesDocumentFrequency() {
        CommentTagsIndex index = new CommentTagsIndex();
        String vid = "vid_test_1";

        assertTrue(index.recordComment(vid, "@alice", "Audio quality is crisp audio audio audio! 0:45"));
        // Exact duplicate re-bind must not double-count.
        assertFalse(index.recordComment(vid, "@alice", "Audio   quality is crisp audio audio audio! 0:45"));
        assertTrue(index.recordComment(vid, "@bob", "Love the audio breakdown at 2:15? Which mic is that?"));
        assertTrue(index.recordComment(vid, "@charlie", "Kya audio bhai amazing pc build https://example.com @alice"));
        assertTrue(index.recordComment(vid, "@dave", "Mic audio sounds studio grade"));
        assertTrue(index.recordComment(vid, "@eve", "Great breakdown of that mic setup"));
        assertTrue(index.recordComment(vid, "@frank", "Anyone else hearing how clean this mic sounds?"));

        SessionSnapshot snap = index.snapshot(vid, 10);
        assertEquals(6, snap.totalComments);
        assertEquals(2, snap.questionCount);
        assertEquals(2, snap.timestampCount);

        assertFalse(snap.topWords.isEmpty());
        assertEquals("audio", snap.topWords.get(0).word);
        // "audio" appeared in 4 distinct comments, not 6 (repeated spam counted once per comment).
        assertEquals(4, snap.topWords.get(0).count);

        // Hinglish stop-words ("kya", "bhai"), URLs, and @alice mentions must be stripped.
        assertTrue(snap.topWords.stream().noneMatch(w -> w.word.equals("kya")
                || w.word.equals("bhai")
                || w.word.equals("alice")
                || w.word.contains("https")));
    }

    @Test
    public void filtersByWordQuestionTimestampAndQuery() {
        CommentTagsIndex index = new CommentTagsIndex();
        String vid = "vid_test_2";

        index.recordComment(vid, "@u1", "Skip to 1:20 for the Linux benchmark");
        index.recordComment(vid, "@u2", "Does this Linux driver work on Fedora?");
        index.recordComment(vid, "@u3", "MacBook battery life looks unreal");

        SessionSnapshot snap = index.snapshot(vid, 20);

        List<CommentItem> linuxOnly = snap.filter("", "linux", CommentTagsIndex.FILTER_ALL);
        assertEquals(2, linuxOnly.size());

        List<CommentItem> questions = snap.filter("", "", CommentTagsIndex.FILTER_QUESTIONS);
        assertEquals(1, questions.size());
        assertEquals("@u2", questions.get(0).author);

        List<CommentItem> timestamps = snap.filter("", "", CommentTagsIndex.FILTER_TIMESTAMPS);
        assertEquals(1, timestamps.size());
        assertEquals("@u1", timestamps.get(0).author);

        List<CommentItem> batteryQuery = snap.filter("macbook battery", "", CommentTagsIndex.FILTER_ALL);
        assertEquals(1, batteryQuery.size());
        assertEquals("@u3", batteryQuery.get(0).author);
    }

    @Test
    public void scopesSessionsAndEvictsOldVideos() {
        CommentTagsIndex index = new CommentTagsIndex();
        index.recordComment("v1", "@a", "First video comment");
        index.recordComment("v2", "@a", "Second video comment");
        index.recordComment("v3", "@a", "Third video comment");
        index.recordComment("v4", "@a", "Fourth video comment");
        index.recordComment("v5", "@a", "Fifth video comment");

        // LRU cap is 4 tracked videos, so v1 is evicted while v5 remains populated.
        assertEquals(0, index.snapshot("v1", 10).totalComments);
        assertEquals(1, index.snapshot("v5", 10).totalComments);
    }
}
