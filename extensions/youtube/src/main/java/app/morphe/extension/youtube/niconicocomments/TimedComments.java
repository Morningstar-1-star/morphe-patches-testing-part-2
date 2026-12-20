/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/4430
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.niconicocomments;

import static app.morphe.extension.youtube.niconicocomments.YouTubeChatSource.getObjectPath;

import android.graphics.Color;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Comments of a regular video that contain a time, such as "1:23 nice", shown at that time.
 */
public final class TimedComments {
    /**
     * A time such as 1:23 or 1:02:03 that is not part of a longer number, such as 12:345.
     */
    private static final Pattern TIME = Pattern.compile(
            "(?<![\\d:])(?:(\\d{1,2}):)?(\\d{1,2}):([0-5]\\d)(?![\\d:])");
    /**
     * Includes the full width and no-break spaces.
     */
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");
    /**
     * Separators between a time and its text, such as in "1:23 - chorus" or "1:00 / 2:00 , 3:00 . wow".
     */
    private static final Pattern EDGE_SEPARATORS = Pattern.compile(
            "^[\\s\\p{Z}\\-–—|/\\\\.,;・:：~〜•·→⇒\\*]+|[\\s\\p{Z}\\-–—|/\\\\,;・:：~〜•·→⇒\\*]+$");
    private static final String COMMENTS_SECTION_ID = "comment-item-section";

    @SuppressWarnings("ClassCanBeRecord")
    static final class Page {
        final List<NiconicoComment> comments;
        @Nullable
        final String continuation;

        Page(List<NiconicoComment> comments, @Nullable String continuation) {
            this.comments = comments;
            this.continuation = continuation;
        }
    }

    @SuppressWarnings("ClassCanBeRecord")
    public static final class RichComment {
        public final String commentId;
        public final String author;
        public final String text;
        public final long timeMs;
        public final String likeCount;

        public RichComment(String commentId, String author, String text, long timeMs, String likeCount) {
            this.commentId = commentId;
            this.author = author;
            this.text = text;
            this.timeMs = timeMs;
            this.likeCount = likeCount;
        }
    }

    @SuppressWarnings("ClassCanBeRecord")
    public static final class RichPage {
        public final List<RichComment> comments;
        @Nullable
        public final String continuation;

        RichPage(List<RichComment> comments, @Nullable String continuation) {
            this.comments = comments;
            this.continuation = continuation;
        }
    }

    @SuppressWarnings("ClassCanBeRecord")
    private static final class TimeMatch {
        final int start;
        final int end;
        final long timeMs;

        TimeMatch(int start, int end, long timeMs) {
            this.start = start;
            this.end = end;
            this.timeMs = timeMs;
        }
    }

    private TimedComments() {
    }

    /**
     * @return The continuation of the comments section of a watch page, or null if the video has no comments.
     */
    @Nullable
    static String findCommentsContinuation(JSONObject initialData) {
        JSONObject results = getObjectPath(initialData,
                "contents", "twoColumnWatchNextResults", "results", "results");
        JSONArray contents = results == null ? null : results.optJSONArray("contents");
        if (contents == null) {
            return null;
        }
        for (int i = 0; i < contents.length(); i++) {
            JSONObject section = getObjectPath(contents.optJSONObject(i), "itemSectionRenderer");
            if (section != null && COMMENTS_SECTION_ID.equals(section.optString("sectionIdentifier"))) {
                return getContinuationToken(section.optJSONArray("contents"));
            }
        }
        return null;
    }

    /**
     * Parses a page of top level comments from the next endpoint.
     */
    static Page parsePage(JSONObject response, long videoLengthMs) {
        List<NiconicoComment> comments = new ArrayList<>();
        JSONObject batchUpdate = getObjectPath(response, "frameworkUpdates", "entityBatchUpdate");
        JSONArray mutations = batchUpdate == null ? null : batchUpdate.optJSONArray("mutations");
        for (int i = 0; mutations != null && i < mutations.length(); i++) {
            JSONObject properties = getObjectPath(mutations.optJSONObject(i),
                    "payload", "commentEntityPayload", "properties");
            if (properties == null || properties.optInt("replyLevel") != 0) {
                continue;
            }
            JSONObject content = properties.optJSONObject("content");
            comments.addAll(parseComment(
                    properties.optString("commentId"),
                    content == null ? "" : content.optString("content"),
                    videoLengthMs
            ));
        }

        // The last item of the comment list loads the next page. Replies have their own items inside the threads.
        String continuation = null;
        JSONArray endpoints = response.optJSONArray("onResponseReceivedEndpoints");
        for (int i = 0; endpoints != null && i < endpoints.length(); i++) {
            JSONObject endpoint = endpoints.optJSONObject(i);
            JSONObject command = getObjectPath(endpoint, "appendContinuationItemsAction");
            if (command == null) {
                command = getObjectPath(endpoint, "reloadContinuationItemsCommand");
            }
            String token = getContinuationToken(command == null ? null : command.optJSONArray("continuationItems"));
            if (token != null) {
                continuation = token;
            }
        }
        return new Page(comments, continuation);
    }

    /**
     * Parses a page of top-level timestamped comments with author and like counts for the Timed Comments sheet.
     */
    static RichPage parseRichPage(JSONObject response, long videoLengthMs) {
        List<RichComment> comments = new ArrayList<>();
        JSONObject batchUpdate = getObjectPath(response, "frameworkUpdates", "entityBatchUpdate");
        JSONArray mutations = batchUpdate == null ? null : batchUpdate.optJSONArray("mutations");
        for (int i = 0; mutations != null && i < mutations.length(); i++) {
            JSONObject payload = getObjectPath(mutations.optJSONObject(i), "payload", "commentEntityPayload");
            if (payload == null) continue;
            JSONObject properties = payload.optJSONObject("properties");
            if (properties == null || properties.optInt("replyLevel") != 0) {
                continue;
            }
            JSONObject content = properties.optJSONObject("content");
            String rawText = content == null ? "" : content.optString("content");
            String commentId = properties.optString("commentId");
            JSONObject authorObj = payload.optJSONObject("author");
            String author = authorObj == null ? "" : authorObj.optString("displayName");
            JSONObject toolbar = payload.optJSONObject("toolbar");
            String likes = "";
            if (toolbar != null) {
                likes = toolbar.optString("likeCountNotliked", "");
                if (likes.isEmpty()) likes = toolbar.optString("likeCountLiked", "");
            }
            for (NiconicoComment nc : parseComment(commentId, rawText, videoLengthMs)) {
                comments.add(new RichComment(commentId, author, nc.text(), nc.videoOffsetMs(), likes));
            }
        }

        String continuation = null;
        JSONArray endpoints = response.optJSONArray("onResponseReceivedEndpoints");
        for (int i = 0; endpoints != null && i < endpoints.length(); i++) {
            JSONObject endpoint = endpoints.optJSONObject(i);
            JSONObject command = getObjectPath(endpoint, "appendContinuationItemsAction");
            if (command == null) {
                command = getObjectPath(endpoint, "reloadContinuationItemsCommand");
            }
            String token = getContinuationToken(command == null ? null : command.optJSONArray("continuationItems"));
            if (token != null) {
                continuation = token;
            }
        }
        return new RichPage(comments, continuation);
    }

    /**
     * Makes one comment for each time in the text. The text after a time is shown at that time,
     * so a list of times shows each part at its own time.
     */
    static List<NiconicoComment> parseComment(String commentId, String text, long videoLengthMs) {
        String flat = WHITESPACE.matcher(text).replaceAll(" ");
        List<TimeMatch> times = new ArrayList<>();
        Matcher matcher = TIME.matcher(flat);
        while (matcher.find()) {
            long timeMs = parseTimeMs(matcher);
            if (timeMs >= 0 && (videoLengthMs <= 0 || timeMs <= videoLengthMs)) {
                times.add(new TimeMatch(matcher.start(), matcher.end(), timeMs));
            }
        }
        if (times.isEmpty()) {
            return Collections.emptyList();
        }

        // Shown at the times that have no text of their own.
        StringBuilder withoutTimes = new StringBuilder();
        int previousEnd = 0;
        for (TimeMatch time : times) {
            withoutTimes.append(flat, previousEnd, time.start).append(' ');
            previousEnd = time.end;
        }
        withoutTimes.append(flat, previousEnd, flat.length());
        String wholeText = clean(WHITESPACE.matcher(withoutTimes).replaceAll(" "));

        List<String> rawSegments = new ArrayList<>(times.size());
        boolean hasWholeOwnedSegment = false;
        for (int i = 0; i < times.size(); i++) {
            TimeMatch time = times.get(i);
            int end = i + 1 < times.size() ? times.get(i + 1).start : flat.length();
            String segment = clean(flat.substring(time.end, end));
            if (i == 0) {
                // Text before the first time, such as "best part 1:23".
                String prefix = clean(flat.substring(0, time.start));
                if (!prefix.isEmpty()) {
                    // A time inside a sentence, such as "the hole at 1:23?", stays in it.
                    segment = segment.isEmpty() ? prefix : clean(flat.substring(0, end));
                }
            }
            if (isMeaninglessPunctuationOrNoise(segment)) {
                segment = "";
            }
            if (!segment.isEmpty() && segment.equalsIgnoreCase(wholeText)) {
                hasWholeOwnedSegment = true;
            }
            rawSegments.add(segment);
        }

        List<NiconicoComment> comments = new ArrayList<>(times.size());
        boolean usedEmptyFallback = false;
        for (int i = 0; i < times.size(); i++) {
            TimeMatch time = times.get(i);
            String segment = rawSegments.get(i);
            if (segment.isEmpty()) {
                boolean hasLaterOwnSegment = false;
                for (int j = i + 1; j < rawSegments.size(); j++) {
                    if (!rawSegments.get(j).isEmpty()) {
                        hasLaterOwnSegment = true;
                        break;
                    }
                }
                // Only fall back to the shared comment text once (or on a trailing paired timestamp),
                // avoiding repeating "wow" across "0:10 . 0:20 , 0:30 / 0:40 wow".
                boolean allowPairTrailingFallback = (i == 1 && times.size() == 2 && !usedEmptyFallback);
                boolean allowSingleFallback = (!hasWholeOwnedSegment && !hasLaterOwnSegment && !usedEmptyFallback);
                if (allowPairTrailingFallback || allowSingleFallback) {
                    segment = wholeText;
                    usedEmptyFallback = true;
                }
            }
            if (!segment.isEmpty()
                    && !isMeaninglessPunctuationOrNoise(segment)
                    && segment.length() <= YouTubeChatSource.MAX_COMMENT_LENGTH) {
                comments.add(new NiconicoComment(commentId + "#" + i, segment, false, Color.TRANSPARENT, time.timeMs));
            }
        }
        return comments;
    }

    /**
     * Rejects isolated punctuation noise (".", ",", "/", ".,/", "---") while preserving
     * genuine short reactions such as "?", "!", "w", "草", numbers, and emojis.
     */
    static boolean isMeaninglessPunctuationOrNoise(@Nullable String text) {
        if (text == null) {
            return true;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return true;
        }
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp) || cp == '?' || cp == '!' || cp == '？' || cp == '！') {
                return false;
            }
            int type = Character.getType(cp);
            if (type == Character.OTHER_SYMBOL || type == Character.MODIFIER_SYMBOL
                    || type == Character.CURRENCY_SYMBOL || cp > 0x2000) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return The time in milliseconds, or -1 if the minutes of a time with hours are not valid.
     */
    private static long parseTimeMs(Matcher matcher) {
        long minutes = Long.parseLong(Objects.requireNonNull(matcher.group(2)));
        long seconds = Long.parseLong(Objects.requireNonNull(matcher.group(3)));
        String hours = matcher.group(1);
        if (hours == null) {
            return (minutes * 60 + seconds) * 1000;
        }
        if (minutes >= 60) {
            return -1;
        }
        return (Long.parseLong(hours) * 3600 + minutes * 60 + seconds) * 1000;
    }

    private static String clean(String text) {
        String cleaned = EDGE_SEPARATORS.matcher(text).replaceAll("");
        if (cleaned.endsWith(".") && !cleaned.endsWith("..") && cleaned.length() <= 3 && isMeaninglessPunctuationOrNoise(cleaned)) {
            return "";
        }
        return cleaned;
    }

    @Nullable
    private static String getContinuationToken(@Nullable JSONArray items) {
        if (items == null || items.length() == 0) {
            return null;
        }
        JSONObject command = getObjectPath(items.optJSONObject(items.length() - 1),
                "continuationItemRenderer", "continuationEndpoint", "continuationCommand");
        String token = command == null ? "" : command.optString("token");
        return token.isEmpty() ? null : token;
    }
}
