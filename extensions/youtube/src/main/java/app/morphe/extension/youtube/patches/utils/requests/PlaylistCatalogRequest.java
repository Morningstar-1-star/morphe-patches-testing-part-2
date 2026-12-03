/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.utils.requests;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * Streams full playlist metadata (including Watch Later and playlists up to 5,000+ items)
 * page-by-page using InnerTube browse continuations, including channel IDs for channel-level categorization.
 */
public final class PlaylistCatalogRequest {

    public static final class CatalogItem {
        public final String videoId;
        public final String title;
        public final String channelId;
        public final String channelName;
        public final String thumbnailUrl;
        public final String lengthText;
        public final long lengthSeconds;
        public final String videoInfo;
        public final int position;

        public CatalogItem(String videoId,
                           String title,
                           String channelId,
                           String channelName,
                           String thumbnailUrl,
                           String lengthText,
                           long lengthSeconds,
                           String videoInfo,
                           int position) {
            this.videoId = videoId;
            this.title = title;
            this.channelId = channelId;
            this.channelName = channelName;
            this.thumbnailUrl = thumbnailUrl;
            this.lengthText = lengthText;
            this.lengthSeconds = lengthSeconds;
            this.videoInfo = videoInfo;
            this.position = position;
        }
    }

    public interface PageListener {
        void onPage(String playlistTitle, List<CatalogItem> pageItems, int pageNumber, boolean isComplete);

        void onError(@Nullable Exception ex);
    }

    private PlaylistCatalogRequest() {
    }

    public static void fetchAllPages(String playlistId,
                                     Map<String, String> requestHeader,
                                     BooleanSupplier isCancelled,
                                     PageListener listener) {
        Utils.verifyOffMainThread();

        final String[] titleHolder = {""};
        final int[] positionCounter = {0};
        final int[] pageCounter = {0};

        try {
            GetPlaylistItemsRequest.fetchPages(
                    PlaylistRoutes.BROWSE_PLAYLIST_SEARCH_VIDEOS,
                    playlistId,
                    requestHeader,
                    (response, page) -> {
                        if (isCancelled.getAsBoolean()) {
                            return false;
                        }
                        if (titleHolder[0].isEmpty()) {
                            titleHolder[0] = parsePlaylistTitle(response);
                        }
                        List<CatalogItem> items = parsePage(page, positionCounter);
                        pageCounter[0]++;
                        listener.onPage(titleHolder[0], items, pageCounter[0], false);
                        return !isCancelled.getAsBoolean();
                    }
            );
            if (!isCancelled.getAsBoolean()) {
                listener.onPage(titleHolder[0], new ArrayList<>(), pageCounter[0], true);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "PlaylistCatalogRequest fetchAllPages failure", ex);
            if (!isCancelled.getAsBoolean()) {
                listener.onError(ex);
            }
        }
    }

    private static String parsePlaylistTitle(JSONObject response) {
        JSONObject header = response.optJSONObject("header");
        if (header == null) return "";
        JSONObject pageHeader = header.optJSONObject("playlistHeaderRenderer");
        if (pageHeader != null) {
            String title = pageHeader.optString("title");
            if (!title.isEmpty()) return title;
            String textTitle = ChannelSearchRequest.parseText(pageHeader.optJSONObject("title"));
            if (!textTitle.isEmpty()) return textTitle;
        }
        JSONObject modernHeader = header.optJSONObject("pageHeaderRenderer");
        return modernHeader == null ? "" : modernHeader.optString("pageTitle");
    }

    private static List<CatalogItem> parsePage(JSONObject page, int[] positionCounter) {
        JSONArray contents = page.optJSONArray("contents");
        if (contents == null || contents.length() == 0) {
            return new ArrayList<>();
        }
        List<CatalogItem> items = new ArrayList<>(contents.length());
        for (int i = 0, len = contents.length(); i < len; i++) {
            JSONObject element = contents.optJSONObject(i);
            JSONObject renderer = element == null ? null : element.optJSONObject("playlistVideoRenderer");
            if (renderer == null) continue;

            String videoId = renderer.optString("videoId");
            String title = ChannelSearchRequest.parseText(renderer.optJSONObject("title"));
            if (videoId.isEmpty() || title.isEmpty()) continue;

            JSONObject bylineObj = renderer.optJSONObject("shortBylineText");
            String channelName = ChannelSearchRequest.parseText(bylineObj);
            String channelId = extractChannelId(bylineObj);
            String lengthText = ChannelSearchRequest.parseText(renderer.optJSONObject("lengthText"));
            long lengthSeconds = parseLengthSeconds(lengthText);
            String thumbnailUrl = parseThumbnailUrl(renderer.optJSONObject("thumbnail"));
            String videoInfo = parseVideoInfo(renderer.optJSONObject("videoInfo"));

            items.add(new CatalogItem(
                    videoId,
                    title,
                    channelId,
                    channelName,
                    thumbnailUrl,
                    lengthText,
                    lengthSeconds,
                    videoInfo,
                    positionCounter[0]++
            ));
        }
        return items;
    }

    private static String extractChannelId(@Nullable JSONObject bylineObj) {
        if (bylineObj == null) return "";
        JSONArray runs = bylineObj.optJSONArray("runs");
        if (runs == null) return "";
        for (int i = 0, len = runs.length(); i < len; i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run == null) continue;
            JSONObject nav = run.optJSONObject("navigationEndpoint");
            if (nav == null) continue;
            JSONObject browse = nav.optJSONObject("browseEndpoint");
            if (browse == null) continue;
            String browseId = browse.optString("browseId");
            if (!browseId.isEmpty()) {
                return browseId;
            }
        }
        return "";
    }

    private static String parseThumbnailUrl(@Nullable JSONObject thumbnailObj) {
        if (thumbnailObj == null) return "";
        JSONArray thumbnails = thumbnailObj.optJSONArray("thumbnails");
        if (thumbnails == null || thumbnails.length() == 0) return "";

        String chosen = "";
        int bestWidth = 0;
        for (int i = 0, len = thumbnails.length(); i < len; i++) {
            JSONObject thumb = thumbnails.optJSONObject(i);
            if (thumb == null) continue;
            String url = thumb.optString("url");
            if (url.isEmpty()) continue;
            int width = thumb.optInt("width", 0);
            if (chosen.isEmpty() || (width <= 480 && width >= bestWidth)) {
                chosen = url;
                bestWidth = width;
            }
        }
        if (chosen.startsWith("//")) {
            return "https:" + chosen;
        }
        return chosen;
    }

    private static String parseVideoInfo(@Nullable JSONObject videoInfo) {
        if (videoInfo == null) return "";
        JSONArray runs = videoInfo.optJSONArray("runs");
        if (runs == null || runs.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0, len = runs.length(); i < len; i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run == null) continue;
            String text = run.optString("text");
            if (text == null || text.trim().isEmpty()) continue;
            // Skip standalone bullet separators if any.
            String trimmed = text.trim();
            if ("•".equals(trimmed) || "·".equals(trimmed)) continue;
            if (sb.length() > 0) sb.append(" • ");
            sb.append(trimmed);
        }
        return sb.toString();
    }

    public static long parseLengthSeconds(@Nullable String lengthText) {
        if (lengthText == null || lengthText.trim().isEmpty()) return 0L;
        String[] parts = lengthText.trim().split(":");
        if (parts.length < 2 || parts.length > 3) return 0L;
        try {
            long total = 0L;
            for (String part : parts) {
                total = total * 60L + Long.parseLong(part.trim());
            }
            return total;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
