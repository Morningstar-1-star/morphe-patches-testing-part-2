/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.notifications;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.patches.utils.ProtoNode;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Passively indexes incoming comment-reply and mention notifications (both push payloads
 * received while Android notifications are disabled and Notifications Inbox responses)
 * into {@link Settings#COMMENT_REPLIES_HISTORY} so users can review and jump to every
 * reply directly inside the app.
 */
public final class CommentRepliesInbox {

    private static final int MAX_ENTRIES = 100;
    private static final Object LOCK = new Object();

    private static final Pattern LINKED_COMMENT_PATTERN =
            Pattern.compile("[?&]lc=([A-Za-z0-9_-]{8,})");
    private static final Pattern WATCH_VIDEO_ID_PATTERN =
            Pattern.compile("(?:[?&]v=|youtu\\.be/|/vi(?:_webp)?/)([A-Za-z0-9_-]{11})");

    public static final class Entry {
        public final String videoId;
        public final String commentId;
        public final String title;
        public final String snippet;
        public final long timestampMs;
        public final String source;

        public Entry(String videoId, String commentId, String title,
                     String snippet, long timestampMs, String source) {
            this.videoId = videoId;
            this.commentId = commentId;
            this.title = title;
            this.snippet = snippet;
            this.timestampMs = timestampMs;
            this.source = source;
        }
    }

    private CommentRepliesInbox() {
    }

    /**
     * Captures a received push notification payload even when OS notifications are muted.
     */
    public static void recordPushNotification(@Nullable byte[] protoBytes) {
        if (protoBytes == null || protoBytes.length == 0 || !Settings.COMMENT_REPLIES_INBOX.get()) {
            return;
        }
        try {
            List<String> texts = extractAllStrings(protoBytes);
            if (texts.isEmpty()) {
                return;
            }
            Entry candidate = extractReplyEntry(texts, "push");
            if (candidate != null) {
                addEntry(candidate);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "recordPushNotification failure", ex);
        }
    }

    /**
     * Captures comment-reply items from a Notifications Inbox response without modifying it.
     */
    public static void recordInboxResponseAsync(@Nullable byte[] body) {
        if (body == null || body.length == 0 || !Settings.COMMENT_REPLIES_INBOX.get()) {
            return;
        }
        final byte[] copy = body.clone();
        Utils.runOnBackgroundThread(() -> recordInboxResponse(copy));
    }

    static void recordInboxResponse(byte[] body) {
        try {
            List<ProtoNode> root = ProtoNode.parse(body);
            if (root == null) {
                return;
            }
            List<Entry> found = new ArrayList<>();
            scanInboxNodes(root, found);
            for (Entry entry : found) {
                addEntry(entry);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "recordInboxResponse failure", ex);
        }
    }

    private static void scanInboxNodes(List<ProtoNode> nodes, List<Entry> out) {
        for (ProtoNode node : nodes) {
            if (node.children == null || node.children.isEmpty()) {
                continue;
            }
            boolean isRowContainer = false;
            List<String> texts = null;
            for (ProtoNode textNode : ProtoNode.textNodes(node.children)) {
                String t = textNode.getText();
                if (t == null) continue;
                if (t.contains("inbox_notification") || t.contains("expandable_inbox_notification")) {
                    isRowContainer = true;
                }
                if (texts == null) texts = new ArrayList<>();
                texts.add(t);
            }
            if (isRowContainer && texts != null) {
                Entry entry = extractReplyEntry(texts, "inbox");
                if (entry != null) {
                    out.add(entry);
                    continue;
                }
            }
            scanInboxNodes(node.children, out);
        }
    }

    @Nullable
    static Entry extractReplyEntry(List<String> rawTexts, String source) {
        String videoId = "";
        String commentId = "";
        List<String> readable = new ArrayList<>();

        for (String raw : rawTexts) {
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            Matcher lcMatcher = LINKED_COMMENT_PATTERN.matcher(raw);
            if (commentId.isEmpty() && lcMatcher.find()) {
                commentId = lcMatcher.group(1);
            }
            Matcher vidMatcher = WATCH_VIDEO_ID_PATTERN.matcher(raw);
            if (videoId.isEmpty() && vidMatcher.find()) {
                videoId = vidMatcher.group(1);
            }
            if (isReadableSentence(raw)) {
                if (!readable.contains(raw)) {
                    readable.add(raw);
                }
            }
        }

        boolean looksLikeComment = !commentId.isEmpty();
        if (!looksLikeComment) {
            for (String text : readable) {
                String lower = text.toLowerCase(Locale.ROOT);
                if (lower.contains("replied")
                        || lower.contains("reply to your comment")
                        || lower.contains("commented on")
                        || lower.contains("mentioned you")
                        || lower.contains("liked your comment")
                        || lower.contains("hearted your comment")) {
                    looksLikeComment = true;
                    break;
                }
            }
        }

        if (!looksLikeComment || (videoId.isEmpty() && commentId.isEmpty())) {
            return null;
        }

        String title = readable.isEmpty() ? ("Video " + videoId) : readable.get(0);
        String snippet = readable.size() >= 2 ? readable.get(1) : title;
        if (snippet.equals(title) && readable.size() >= 3) {
            snippet = readable.get(2);
        } else if (readable.size() >= 3) {
            String extra = readable.get(2);
            if (!extra.isEmpty() && !extra.equals(title) && !extra.equals(snippet)) {
                snippet = snippet + "\n\u21b3 " + extra;
            }
        }
        return new Entry(videoId, commentId, truncate(title, 140), truncate(snippet, 260),
                System.currentTimeMillis(), source);
    }

    private static boolean isReadableSentence(String s) {
        if (s.length() < 4 || s.length() > 300) return false;
        if (s.startsWith("http://") || s.startsWith("https://")
                || s.startsWith("/") || s.contains(".e") || s.startsWith("yt_")
                || s.startsWith("FE") || s.startsWith("UC") || s.startsWith("Eg")) {
            return false;
        }
        int spaces = 0;
        int control = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ') spaces++;
            if (c < 0x20 && c != '\n') control++;
        }
        return control == 0 && (spaces >= 1 || s.length() <= 60);
    }

    private static List<String> extractAllStrings(byte[] bytes) {
        List<String> out = new ArrayList<>();
        try {
            List<ProtoNode> nodes = ProtoNode.parse(bytes);
            if (nodes != null) {
                for (ProtoNode textNode : ProtoNode.textNodes(nodes)) {
                    String t = textNode.getText();
                    if (t != null && !t.isEmpty()) {
                        out.add(t);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) {
            String ascii = new String(bytes, StandardCharsets.UTF_8);
            for (String part : ascii.split("[\\x00-\\x1F]+")) {
                if (part.length() >= 4) {
                    out.add(part);
                }
            }
        }
        return out;
    }

    @NonNull
    public static List<Entry> getEntries() {
        synchronized (LOCK) {
            return loadLocked();
        }
    }

    public static void addEntry(@NonNull Entry entry) {
        synchronized (LOCK) {
            List<Entry> list = loadLocked();
            list.removeIf(existing ->
                    (!entry.commentId.isEmpty() && entry.commentId.equals(existing.commentId))
                            || (entry.videoId.equals(existing.videoId)
                            && entry.snippet.equals(existing.snippet)));
            list.add(0, entry);
            while (list.size() > MAX_ENTRIES) {
                list.remove(list.size() - 1);
            }
            saveLocked(list);
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            Settings.COMMENT_REPLIES_HISTORY.save("[]");
        }
    }

    public static void openCommentThread(@NonNull Context context,
                                         @NonNull String videoId,
                                         @Nullable String commentId) {
        if (videoId.isEmpty()) {
            return;
        }
        try {
            StringBuilder url = new StringBuilder("https://www.youtube.com/watch?v=").append(videoId);
            if (commentId != null && !commentId.isEmpty()) {
                url.append("&lc=").append(Uri.encode(commentId));
            }
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url.toString()));
            intent.setPackage(context.getPackageName());
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "openCommentThread failure", ex);
        }
    }

    private static List<Entry> loadLocked() {
        List<Entry> list = new ArrayList<>();
        String raw = Settings.COMMENT_REPLIES_HISTORY.get();
        if (raw == null || raw.isEmpty()) {
            return list;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String videoId = obj.optString("v", "");
                String commentId = obj.optString("lc", "");
                if (videoId.isEmpty() && commentId.isEmpty()) continue;
                list.add(new Entry(
                        videoId,
                        commentId,
                        obj.optString("t", ""),
                        obj.optString("s", ""),
                        obj.optLong("ts", 0L),
                        obj.optString("src", "push")
                ));
            }
        } catch (Exception ex) {
            Logger.printException(() -> "Failed to load comment replies history", ex);
        }
        return list;
    }

    private static void saveLocked(List<Entry> list) {
        try {
            JSONArray array = new JSONArray();
            for (Entry e : list) {
                JSONObject obj = new JSONObject();
                obj.put("v", e.videoId);
                obj.put("lc", e.commentId);
                obj.put("t", e.title);
                obj.put("s", e.snippet);
                obj.put("ts", e.timestampMs);
                obj.put("src", e.source);
                array.put(obj);
            }
            Settings.COMMENT_REPLIES_HISTORY.save(array.toString());
        } catch (Exception ex) {
            Logger.printException(() -> "Failed to save comment replies history", ex);
        }
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "\u2026";
    }
}
