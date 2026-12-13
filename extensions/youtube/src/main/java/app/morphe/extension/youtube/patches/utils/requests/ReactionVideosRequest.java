/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.utils.requests;

import android.os.Build;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.requests.Route;

/**
 * Fetches and scores YouTube reaction videos related to the currently playing video
 * using InnerTube search without needing an API key.
 */
public final class ReactionVideosRequest {

    public static final class ReactionVideo {
        public final String videoId;
        public final String title;
        public final String channelName;
        public final String thumbnailUrl;
        public final String lengthText;
        public final String metadataText;
        public final int relevanceScore;

        public ReactionVideo(String videoId, String title, String channelName,
                             String thumbnailUrl, String lengthText, String metadataText, int relevanceScore) {
            this.videoId = videoId;
            this.title = title;
            this.channelName = channelName;
            this.thumbnailUrl = thumbnailUrl;
            this.lengthText = lengthText;
            this.metadataText = metadataText;
            this.relevanceScore = relevanceScore;
        }
    }

    private static final Route.CompiledRoute SEARCH_ROUTE =
            new Route(Route.Method.POST, "search?prettyPrint=false").compile();

    private static final Set<String> STOPWORDS = Set.of(
            "the", "and", "for", "with", "this", "that", "from", "into", "over",
            "official", "video", "full", "hd", "4k", "1080p", "episode", "part", "new", "vs"
    );

    private static final Set<String> REACTION_SIGNALS = Set.of(
            "reaction", "reactions", "reacts", "reacting", "react", "first time watching",
            "watch along", "blind reaction", "honest reaction", "review reaction",
            "youtuber reacts", "reacts to", "watching for the first time"
    );

    private static final Map<String, List<ReactionVideo>> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<ReactionVideo>> eldest) {
                    return size() > 20;
                }
            });

    private ReactionVideosRequest() {
    }

    public static List<ReactionVideo> fetchReactions(
            String originalVideoId,
            String originalTitle,
            String originalChannel
    ) {
        Utils.verifyOffMainThread();
        if (originalVideoId == null || originalVideoId.isEmpty() || originalTitle == null || originalTitle.isEmpty()) {
            return Collections.emptyList();
        }
        List<ReactionVideo> cached = CACHE.get(originalVideoId);
        if (cached != null) {
            return cached;
        }

        String cleanedQuery = cleanSearchQuery(originalTitle) + " reaction";
        List<ReactionVideo> candidates = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        HttpURLConnection conn = null;
        try {
            byte[] body = createSearchBody(cleanedQuery);
            // Public search using WEB client context should not attach ANDROID OAuth headers.
            conn = PlaylistRoutes.getConnection(SEARCH_ROUTE, Collections.emptyMap());
            conn.setFixedLengthStreamingMode(body.length);
            try (java.io.OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            if (conn.getResponseCode() == Requester.HTTP_STATUS_CODE_SUCCESS) {
                JSONObject json = Requester.parseJSONObject(conn);
                if (json != null) {
                    collectVideos(json, candidates, seenIds);
                }
            }
        } catch (IOException ex) {
            Logger.printDebug(() -> "ReactionVideosRequest network error: " + ex.getMessage());
        } catch (Exception ex) {
            Logger.printException(() -> "ReactionVideosRequest failed", ex);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        List<ReactionVideo> filtered = filterAndRank(
                originalVideoId, originalChannel, originalTitle, candidates);
        if (!filtered.isEmpty()) {
            CACHE.put(originalVideoId, filtered);
        }
        return filtered;
    }

    public static String cleanSearchQuery(String rawTitle) {
        String s = rawTitle.replaceAll("[\\[\\]()|•·]+", " ")
                .replaceAll("(?i)\\b(official\\s+trailer|official\\s+video|full\\s+movie|4k|1080p|hd)\\b", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (s.length() > 80) {
            s = s.substring(0, 80).trim();
        }
        return s.isEmpty() ? rawTitle : s;
    }

    public static List<ReactionVideo> filterAndRank(
            String originalVideoId,
            @Nullable String originalChannel,
            String originalTitle,
            List<ReactionVideo> candidates
    ) {
        Set<String> origTokens = significantTokens(originalTitle);
        String origChLower = originalChannel == null ? "" : originalChannel.trim().toLowerCase(Locale.ROOT);
        List<ReactionVideo> out = new ArrayList<>();

        for (ReactionVideo v : candidates) {
            if (v.videoId.equals(originalVideoId)) {
                continue;
            }
            if (!origChLower.isEmpty() && origChLower.equalsIgnoreCase(v.channelName.trim())) {
                // Skip self-uploads from the exact same original channel.
                continue;
            }
            int score = scoreReactionRelevance(origTokens, v.title, v.channelName);
            if (score >= 4) {
                out.add(new ReactionVideo(
                        v.videoId, v.title, v.channelName, v.thumbnailUrl,
                        v.lengthText, v.metadataText, score));
            }
        }

        out.sort((a, b) -> Integer.compare(b.relevanceScore, a.relevanceScore));
        return out;
    }

    public static int scoreReactionRelevance(Set<String> origTokens, String candTitle, String candChannel) {
        String titleLower = candTitle == null ? "" : candTitle.toLowerCase(Locale.ROOT);
        String chLower = candChannel == null ? "" : candChannel.toLowerCase(Locale.ROOT);
        boolean hasReactionSignal = false;
        for (String sig : REACTION_SIGNALS) {
            if (titleLower.contains(sig) || chLower.contains("react")) {
                hasReactionSignal = true;
                break;
            }
        }
        Set<String> candTokens = significantTokens(titleLower);
        int overlap = 0;
        for (String t : origTokens) {
            if (candTokens.contains(t)) {
                overlap++;
            }
        }
        if (!hasReactionSignal) {
            return 0;
        }
        if (origTokens.isEmpty()) {
            return 4;
        }
        return (overlap == 0) ? 1 : (3 + overlap * 3);
    }

    static Set<String> significantTokens(String text) {
        Set<String> tokens = new HashSet<>();
        if (text == null) return tokens;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                cur.append(Character.toLowerCase(c));
            } else if (cur.length() > 0) {
                addTokenIfSignificant(tokens, cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            addTokenIfSignificant(tokens, cur.toString());
        }
        return tokens;
    }

    private static void addTokenIfSignificant(Set<String> tokens, String tok) {
        if (tok.length() >= 3 && !STOPWORDS.contains(tok)) {
            tokens.add(tok);
        }
    }

    private static void collectVideos(@Nullable Object node, List<ReactionVideo> out, Set<String> seen) {
        if (node instanceof JSONObject obj) {
            JSONObject vr = obj.optJSONObject("videoRenderer");
            if (vr == null) vr = obj.optJSONObject("compactVideoRenderer");
            if (vr != null) {
                parseVideoRenderer(vr, out, seen);
            }
            JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String key = names.optString(i);
                    collectVideos(obj.opt(key), out, seen);
                }
            }
        } else if (node instanceof JSONArray arr) {
            for (int i = 0; i < arr.length(); i++) {
                collectVideos(arr.opt(i), out, seen);
            }
        }
    }

    private static void parseVideoRenderer(JSONObject vr, List<ReactionVideo> out, Set<String> seen) {
        String vid = vr.optString("videoId");
        if (vid.isEmpty() || !seen.add(vid)) {
            return;
        }
        String title = ChannelSearchRequest.parseText(vr.optJSONObject("title"));
        if (title.isEmpty()) return;

        String channel = ChannelSearchRequest.parseText(vr.optJSONObject("ownerText"));
        if (channel.isEmpty()) {
            channel = ChannelSearchRequest.parseText(vr.optJSONObject("longBylineText"));
        }
        if (channel.isEmpty()) {
            channel = ChannelSearchRequest.parseText(vr.optJSONObject("shortBylineText"));
        }
        String length = ChannelSearchRequest.parseText(vr.optJSONObject("lengthText"));
        String views = ChannelSearchRequest.parseText(vr.optJSONObject("shortViewCountText"));
        String published = ChannelSearchRequest.parseText(vr.optJSONObject("publishedTimeText"));
        String meta = views.isEmpty() ? published : (published.isEmpty() ? views : views + " • " + published);

        String thumb = "";
        JSONObject thumbObj = vr.optJSONObject("thumbnail");
        JSONArray thumbs = thumbObj == null ? null : thumbObj.optJSONArray("thumbnails");
        if (thumbs != null && thumbs.length() > 0) {
            thumb = thumbs.optJSONObject(thumbs.length() - 1).optString("url");
            if (thumb.startsWith("//")) thumb = "https:" + thumb;
        }
        if (thumb.isEmpty()) {
            thumb = "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg";
        }
        out.add(new ReactionVideo(vid, title, channel, thumb, length, meta, 0));
    }

    private static byte[] createSearchBody(String query) {
        try {
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB");
            client.put("clientVersion", "2.20250601.00.00");
            client.put("osName", "Android");
            client.put("osVersion", Build.VERSION.RELEASE);
            Locale loc = Locale.getDefault();
            client.put("hl", loc.getLanguage());
            client.put("gl", loc.getCountry());
            JSONObject context = new JSONObject();
            context.put("client", client);
            JSONObject body = new JSONObject();
            body.put("context", context);
            body.put("query", query);
            return body.toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return new byte[0];
        }
    }
}
