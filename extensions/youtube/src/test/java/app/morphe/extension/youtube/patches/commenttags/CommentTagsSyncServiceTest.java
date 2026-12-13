package app.morphe.extension.youtube.patches.commenttags;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;

public class CommentTagsSyncServiceTest {

    @Test
    public void parsesContinuationAndCommentMutationsCleanly() throws Exception {
        JSONObject contItem = new JSONObject().put("continuationItemRenderer",
                new JSONObject().put("continuationEndpoint",
                        new JSONObject().put("continuationCommand",
                                new JSONObject().put("token", "TOKEN_PAGE_1"))));
        JSONObject itemSection = new JSONObject()
                .put("sectionIdentifier", "comment-item-section")
                .put("contents", new JSONArray().put(contItem));
        JSONObject nextPayload = new JSONObject().put("contents",
                new JSONObject().put("twoColumnWatchNextResults",
                        new JSONObject().put("results",
                                new JSONObject().put("results",
                                        new JSONObject().put("contents",
                                                new JSONArray().put(new JSONObject()
                                                        .put("itemSectionRenderer", itemSection)))))));
        Assert.assertEquals("TOKEN_PAGE_1", CommentTagsSyncService.findCommentsContinuation(nextPayload));

        JSONObject mutation1 = new JSONObject().put("payload",
                new JSONObject().put("commentEntityPayload", new JSONObject()
                        .put("author", new JSONObject().put("displayName", "@Alice"))
                        .put("properties", new JSONObject()
                                .put("replyLevel", 0)
                                .put("content", new JSONObject().put("content", "Soundtrack at 1:42 slaps")))));
        JSONObject mutation2 = new JSONObject().put("payload",
                new JSONObject().put("commentEntityPayload", new JSONObject()
                        .put("author", new JSONObject().put("displayName", "@ReplyUser"))
                        .put("properties", new JSONObject()
                                .put("replyLevel", 1)
                                .put("content", new JSONObject().put("content", "Nested reply should be skipped")))));
        JSONObject cont2 = new JSONObject().put("continuationItemRenderer",
                new JSONObject().put("continuationEndpoint",
                        new JSONObject().put("continuationCommand",
                                new JSONObject().put("token", "TOKEN_PAGE_2"))));
        JSONObject pageResponse = new JSONObject()
                .put("frameworkUpdates", new JSONObject()
                        .put("entityBatchUpdate", new JSONObject()
                                .put("mutations", new JSONArray().put(mutation1).put(mutation2))))
                .put("onResponseReceivedEndpoints", new JSONArray()
                        .put(new JSONObject().put("appendContinuationItemsAction",
                                new JSONObject().put("continuationItems", new JSONArray().put(cont2)))));

        CommentTagsIndex index = new CommentTagsIndex();
        int added = CommentTagsSyncService.parseAndIndexMutations(index, "vid12345678", pageResponse);
        Assert.assertEquals(1, added);
        Assert.assertEquals("TOKEN_PAGE_2", CommentTagsSyncService.findNextContinuation(pageResponse));
        CommentTagsIndex.SessionSnapshot snap = index.snapshot("vid12345678", 10);
        Assert.assertEquals(1, snap.totalComments);
        Assert.assertEquals(1, snap.timestampCount);
    }
}
