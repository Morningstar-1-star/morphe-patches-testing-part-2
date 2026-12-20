/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.commenttags;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Automatically fetches top-level comments for a video via InnerTube {@code /youtubei/v1/next}
 * so {@link CommentTagsIndex} and {@link CommentTagsSheet} work immediately without manual scrolling.
 */
public final class CommentTagsSyncService {

    private static final String INNERTUBE_NEXT = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false";
    private static final String WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36";
    private static final String WEB_CLIENT_VERSION = "2.20260401.00.00";
    private static final String COMMENTS_SECTION_ID = "comment-item-section";
    private static final int MAX_SYNC_PAGES = 8;
    private static final int TARGET_COMMENTS_FOR_AUTO = 240;

    private static final Set<String> activeVideos = ConcurrentHashMap.newKeySet();
    private static final Set<String> completedVideos = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static volatile String activeTargetVideoId = "";

    private CommentTagsSyncService() {
    }

    public static void triggerForVideoIfEnabled(@Nullable String videoId, boolean force) {
        if (videoId == null || videoId.length() != 11) {
            return;
        }
        if (!Settings.COMMENT_SEARCH.get() || !Settings.COMMENT_TAGS.get()) {
            return;
        }
        if (!force && !Settings.COMMENT_TAGS_AUTO_SYNC.get()) {
            return;
        }
        activeTargetVideoId = videoId;
        if (!force && completedVideos.contains(videoId)) {
            return;
        }
        if (!activeVideos.add(videoId)) {
            return;
        }

        Utils.runOnBackgroundThread(() -> {
            try {
                syncVideoComments(videoId, force);
            } catch (Exception ex) {
                Logger.printDebug(() -> "Auto comment tags sync failed for " + videoId + ": " + ex.getMessage());
            } finally {
                activeVideos.remove(videoId);
            }
        });
    }

    public static boolean isSyncing(@Nullable String videoId) {
        return videoId != null && activeVideos.contains(videoId);
    }

    private static void syncVideoComments(String videoId, boolean force) throws Exception {
        CommentTagsIndex index = CommentTagsIndex.getInstance();
        if (!force && index.snapshot(videoId, 1).totalComments >= TARGET_COMMENTS_FOR_AUTO) {
            completedVideos.add(videoId);
            return;
        }

        JSONObject initialNext = postWebNext(new JSONObject().put("videoId", videoId));
        String continuation = findCommentsContinuation(initialNext);
        if (continuation == null || continuation.isEmpty()) {
            return;
        }

        for (int page = 0; page < MAX_SYNC_PAGES && continuation != null && !continuation.isEmpty(); page++) {
            if (!force && !videoId.equals(activeTargetVideoId)) {
                break;
            }
            JSONObject pageJson = postWebNext(new JSONObject().put("continuation", continuation));
            int added = parseAndIndexMutations(index, videoId, pageJson);
            if (added > 0) {
                index.notifyVideoUpdated(videoId);
            }
            continuation = findNextContinuation(pageJson);
            if (index.snapshot(videoId, 1).totalComments >= TARGET_COMMENTS_FOR_AUTO) {
                break;
            }
        }
        completedVideos.add(videoId);
        index.notifyVideoUpdated(videoId);
    }

    static int parseAndIndexMutations(CommentTagsIndex index, String videoId, @Nullable JSONObject response) {
        if (response == null) {
            return 0;
        }
        JSONObject frameworkUpdates = response.optJSONObject("frameworkUpdates");
        JSONObject batch = frameworkUpdates == null ? null : frameworkUpdates.optJSONObject("entityBatchUpdate");
        JSONArray mutations = batch == null ? null : batch.optJSONArray("mutations");
        if (mutations == null || mutations.length() == 0) {
            return 0;
        }

        int added = 0;
        for (int i = 0, len = mutations.length(); i < len; i++) {
            JSONObject payload = mutations.optJSONObject(i);
            payload = payload == null ? null : payload.optJSONObject("payload");
            JSONObject commentPayload = payload == null ? null : payload.optJSONObject("commentEntityPayload");
            if (commentPayload == null) {
                continue;
            }
            JSONObject properties = commentPayload.optJSONObject("properties");
            if (properties == null || properties.optInt("replyLevel", 0) != 0) {
                continue;
            }
            JSONObject contentObj = properties.optJSONObject("content");
            String body = contentObj == null ? "" : contentObj.optString("content", "");
            if (body.isEmpty()) {
                continue;
            }
            JSONObject authorObj = commentPayload.optJSONObject("author");
            String author = authorObj == null ? "" : authorObj.optString("displayName", "");
            if (index.recordComment(videoId, author, body)) {
                added++;
            }
        }
        return added;
    }

    @Nullable
    static String findCommentsContinuation(@Nullable JSONObject nextResponse) {
        if (nextResponse == null) {
            return null;
        }
        JSONObject contentsRoot = nextResponse.optJSONObject("contents");
        JSONObject twoCol = contentsRoot == null ? null : contentsRoot.optJSONObject("twoColumnWatchNextResults");
        JSONObject results = twoCol == null ? null : twoCol.optJSONObject("results");
        JSONObject innerResults = results == null ? null : results.optJSONObject("results");
        JSONArray items = innerResults == null ? null : innerResults.optJSONArray("contents");
        if (items == null) {
            return null;
        }
        for (int i = 0, len = items.length(); i < len; i++) {
            JSONObject item = items.optJSONObject(i);
            JSONObject section = item == null ? null : item.optJSONObject("itemSectionRenderer");
            if (section == null) {
                continue;
            }
            String identifier = section.optString("sectionIdentifier", "");
            String targetId = section.optString("targetId", "");
            if (COMMENTS_SECTION_ID.equals(identifier) || "comments-section".equals(targetId)) {
                String token = extractContinuationFromArray(section.optJSONArray("contents"));
                if (token != null) {
                    return token;
                }
            }
        }
        return null;
    }

    @Nullable
    static String findNextContinuation(@Nullable JSONObject response) {
        if (response == null) {
            return null;
        }
        JSONArray endpoints = response.optJSONArray("onResponseReceivedEndpoints");
        if (endpoints == null) {
            return null;
        }
        for (int i = 0, len = endpoints.length(); i < len; i++) {
            JSONObject ep = endpoints.optJSONObject(i);
            if (ep == null) continue;
            JSONObject action = ep.optJSONObject("appendContinuationItemsAction");
            if (action == null) {
                action = ep.optJSONObject("reloadContinuationItemsCommand");
            }
            if (action != null) {
                String token = extractContinuationFromArray(action.optJSONArray("continuationItems"));
                if (token != null) {
                    return token;
                }
            }
        }
        return null;
    }

    @Nullable
    private static String extractContinuationFromArray(@Nullable JSONArray items) {
        if (items == null || items.length() == 0) {
            return null;
        }
        for (int i = items.length() - 1; i >= 0; i--) {
            JSONObject obj = items.optJSONObject(i);
            JSONObject cont = obj == null ? null : obj.optJSONObject("continuationItemRenderer");
            JSONObject ep = cont == null ? null : cont.optJSONObject("continuationEndpoint");
            JSONObject cmd = ep == null ? null : ep.optJSONObject("continuationCommand");
            if (cmd != null) {
                String token = cmd.optString("token", "");
                if (!token.isEmpty()) {
                    return token;
                }
            }
        }
        return null;
    }

    private static JSONObject postWebNext(JSONObject payload) throws Exception {
        JSONObject client = new JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", WEB_CLIENT_VERSION)
                .put("hl", "en")
                .put("gl", "US");
        payload.put("context", new JSONObject().put("client", client));

        HttpURLConnection conn = (HttpURLConnection) new URL(INNERTUBE_NEXT).openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(15_000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", WEB_USER_AGENT);
        conn.setRequestProperty("Origin", "https://www.youtube.com");
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(body.length);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(body);
        }
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("InnerTube /next HTTP " + code);
            }
            return Requester.parseJSONObject(conn);
        } finally {
            conn.disconnect();
        }
    }
}
