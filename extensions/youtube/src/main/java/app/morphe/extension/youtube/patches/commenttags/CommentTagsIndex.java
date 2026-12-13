/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.commenttags;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java bounded in-memory indexer for loaded YouTube comments per video.
 * <p>
 * Tracks unique comments (deduplicated by author + normalized body so repeated spans or scrolling
 * re-binds never double-count) and computes document-frequency top word tags across distinct comments.
 */
public final class CommentTagsIndex {

    public static final int FILTER_ALL = 0;
    public static final int FILTER_QUESTIONS = 1;
    public static final int FILTER_TIMESTAMPS = 2;

    private static final int MAX_TRACKED_VIDEOS = 8;
    private static final int MAX_COMMENTS_PER_VIDEO = 1500;
    private static final java.util.concurrent.CopyOnWriteArrayList<VideoListener> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public interface VideoListener {
        void onCommentsUpdated(String videoId);
    }
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+|www\\.\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile("\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b");

    private static final Set<String> SHORT_KEEP_TOKENS = new HashSet<>(Arrays.asList(
            "ai", "pc", "uk", "us", "eu", "un", "4k", "8k", "hd", "tv", "vr", "ar",
            "ui", "ux", "os", "v2", "v3", "f1", "op", "mc", "cs", "go"
    ));

    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            // English pronouns / articles / auxiliaries / common YouTube filler
            "the", "and", "for", "that", "with", "you", "this", "but", "not", "are",
            "from", "was", "have", "has", "had", "they", "his", "her", "she", "him",
            "who", "what", "when", "where", "why", "how", "can", "could", "will", "would",
            "should", "been", "being", "were", "just", "like", "more", "some", "than",
            "then", "them", "their", "there", "these", "those", "into", "over", "after",
            "before", "only", "very", "really", "actually", "literally", "even", "still",
            "about", "all", "one", "two", "much", "many", "most", "other", "such",
            "your", "our", "out", "off", "too", "also", "because", "here", "why",
            "its", "it's", "i'm", "you're", "don't", "didn't", "can't", "won't", "isn't",
            "im", "dont", "didnt", "cant", "wont", "isnt", "ive", "youre", "thats",
            "get", "got", "make", "made", "know", "think", "see", "look", "want", "need",
            "video", "videos", "watch", "watching", "watched", "comment", "comments",
            "channel", "subscribe", "subscribed", "subscribers", "bro", "dude", "man", "guys",
            "good", "great", "best", "nice", "love", "loved", "lol", "lmao", "omg", "wtf",
            "first", "anyone", "someone", "everyone", "people", "thing", "things", "way",
            "time", "year", "years", "day", "days", "today", "now", "back", "well", "ever",
            // Hinglish / Hindi conversational filler words
            "hai", "hain", "kya", "nahi", "nhi", "kar", "karo", "kr", "kiya", "kaise",
            "mein", "me", "bhi", "par", "aur", "tha", "thi", "the", "hota", "hoti",
            "raha", "rahi", "rahe", "woh", "yeh", "ye", "wo", "koi", "kuch", "sab",
            "bahut", "bohot", "bhai", "yaar", "dost", "sir", "ji", "toh", "tab", "jab",
            "abhi", "phir", "fir", "bas", "lekin", "magar", "agar", "kyu", "kyun", "kyunki",
            "hum", "tum", "aap", "mera", "meri", "mere", "tera", "teri", "apna", "apni",
            "wala", "wali", "wale", "dekh", "dekho", "dekha", "samajh", "baat", "bol"
    ));

    public static final class CommentItem {
        public final String author;
        public final String body;
        public final String searchLower;
        public final boolean hasQuestion;
        public final boolean hasTimestamp;
        public final Set<String> tokens;

        CommentItem(String author, String body, String searchLower,
                    boolean hasQuestion, boolean hasTimestamp, Set<String> tokens) {
            this.author = author;
            this.body = body;
            this.searchLower = searchLower;
            this.hasQuestion = hasQuestion;
            this.hasTimestamp = hasTimestamp;
            this.tokens = tokens;
        }
    }

    public static final class WordStat {
        public final String word;
        public final int count;

        public WordStat(String word, int count) {
            this.word = word;
            this.count = count;
        }
    }

    public static final class SessionSnapshot {
        public final String videoId;
        public final int totalComments;
        public final int questionCount;
        public final int timestampCount;
        public final List<WordStat> topWords;
        public final List<CommentItem> comments;

        SessionSnapshot(String videoId,
                        int totalComments,
                        int questionCount,
                        int timestampCount,
                        List<WordStat> topWords,
                        List<CommentItem> comments) {
            this.videoId = videoId;
            this.totalComments = totalComments;
            this.questionCount = questionCount;
            this.timestampCount = timestampCount;
            this.topWords = topWords;
            this.comments = comments;
        }

        public List<CommentItem> filter(String query, String selectedWord, int quickFilter) {
            String[] terms = parseQueryTerms(query);
            boolean hasWord = selectedWord != null && !selectedWord.trim().isEmpty();
            String wordLower = hasWord ? selectedWord.trim().toLowerCase(Locale.ROOT) : "";

            List<CommentItem> out = new ArrayList<>(comments.size());
            for (int i = 0, len = comments.size(); i < len; i++) {
                CommentItem c = comments.get(i);
                if (quickFilter == FILTER_QUESTIONS && !c.hasQuestion) continue;
                if (quickFilter == FILTER_TIMESTAMPS && !c.hasTimestamp) continue;
                if (hasWord && !c.tokens.contains(wordLower) && !c.searchLower.contains(wordLower)) {
                    continue;
                }
                if (terms.length > 0 && !matchesAllTerms(c.searchLower, terms)) {
                    continue;
                }
                out.add(c);
            }
            return out;
        }
    }

    private static final class VideoBucket {
        final String videoId;
        final Map<String, CommentItem> dedupComments = new LinkedHashMap<>();
        final Map<String, Integer> wordDocFreq = new HashMap<>();
        int questionCount = 0;
        int timestampCount = 0;

        VideoBucket(String videoId) {
            this.videoId = videoId;
        }
    }

    private static final CommentTagsIndex INSTANCE = new CommentTagsIndex();

    public static CommentTagsIndex getInstance() {
        return INSTANCE;
    }

    private final Map<String, VideoBucket> videoBuckets = new LinkedHashMap<>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, VideoBucket> eldest) {
            return size() > MAX_TRACKED_VIDEOS;
        }
    };

    public CommentTagsIndex() {
    }

    public synchronized boolean recordComment(String videoId, String author, String body) {
        if (videoId == null || videoId.isEmpty() || body == null) {
            return false;
        }
        String trimmedBody = body.trim();
        if (trimmedBody.isEmpty()) {
            return false;
        }
        String safeAuthor = author == null ? "" : author.trim();
        String dedupKey = normalizeForDedup(safeAuthor) + "\0" + normalizeForDedup(trimmedBody);

        VideoBucket bucket = videoBuckets.get(videoId);
        if (bucket == null) {
            bucket = new VideoBucket(videoId);
            videoBuckets.put(videoId, bucket);
        }

        if (bucket.dedupComments.containsKey(dedupKey)
                || bucket.dedupComments.size() >= MAX_COMMENTS_PER_VIDEO) {
            return false;
        }

        Set<String> tokens = extractMeaningfulWords(trimmedBody);
        boolean hasQuestion = trimmedBody.indexOf('?') >= 0;
        boolean hasTimestamp = TIMESTAMP_PATTERN.matcher(trimmedBody).find();
        String searchLower = (safeAuthor + "\n" + trimmedBody).toLowerCase(Locale.ROOT);

        CommentItem item = new CommentItem(
                safeAuthor, trimmedBody, searchLower, hasQuestion, hasTimestamp, tokens
        );
        bucket.dedupComments.put(dedupKey, item);
        if (hasQuestion) bucket.questionCount++;
        if (hasTimestamp) bucket.timestampCount++;

        for (String token : tokens) {
            bucket.wordDocFreq.put(token, bucket.wordDocFreq.getOrDefault(token, 0) + 1);
        }
        return true;
    }

    public synchronized SessionSnapshot snapshot(String videoId, int maxTopWords) {
        VideoBucket bucket = videoId == null ? null : videoBuckets.get(videoId);
        if (bucket == null || bucket.dedupComments.isEmpty()) {
            return new SessionSnapshot(
                    videoId == null ? "" : videoId,
                    0, 0, 0,
                    Collections.emptyList(),
                    Collections.emptyList()
            );
        }

        List<WordStat> stats = new ArrayList<>(bucket.wordDocFreq.size());
        for (Map.Entry<String, Integer> entry : bucket.wordDocFreq.entrySet()) {
            int count = entry.getValue();
            // Once at least 4 comments are loaded, require word in >=2 distinct comments
            // unless fewer total words exist, cutting one-off noise cleanly.
            if (bucket.dedupComments.size() >= 6 && count < 2) {
                continue;
            }
            stats.add(new WordStat(entry.getKey(), count));
        }

        if (stats.isEmpty() && !bucket.wordDocFreq.isEmpty()) {
            for (Map.Entry<String, Integer> entry : bucket.wordDocFreq.entrySet()) {
                stats.add(new WordStat(entry.getKey(), entry.getValue()));
            }
        }

        stats.sort((a, b) -> {
            int cmp = Integer.compare(b.count, a.count);
            return cmp != 0 ? cmp : a.word.compareTo(b.word);
        });
        if (maxTopWords > 0 && stats.size() > maxTopWords) {
            stats = new ArrayList<>(stats.subList(0, maxTopWords));
        }

        return new SessionSnapshot(
                bucket.videoId,
                bucket.dedupComments.size(),
                bucket.questionCount,
                bucket.timestampCount,
                Collections.unmodifiableList(stats),
                Collections.unmodifiableList(new ArrayList<>(bucket.dedupComments.values()))
        );
    }

    public synchronized void clearVideo(String videoId) {
        if (videoId != null) {
            videoBuckets.remove(videoId);
        }
    }

    public void addListener(VideoListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(VideoListener listener) {
        listeners.remove(listener);
    }

    public void notifyVideoUpdated(String videoId) {
        if (videoId == null || listeners.isEmpty()) {
            return;
        }
        for (VideoListener listener : listeners) {
            try {
                listener.onCommentsUpdated(videoId);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Extracts unique meaningful word tokens from a comment body, stripping URLs, pure numbers,
     * mentions, and EN/Hinglish/Hindi stop-words.
     */
    public static Set<String> extractMeaningfulWords(String body) {
        if (body == null || body.isEmpty()) {
            return Collections.emptySet();
        }
        String scrubbed = URL_PATTERN.matcher(body).replaceAll(" ");
        Set<String> uniqueTokens = new HashSet<>(12);
        StringBuilder current = new StringBuilder(16);
        int len = scrubbed.length();
        boolean skippingMention = false;

        for (int i = 0; i <= len; i++) {
            char c = i < len ? scrubbed.charAt(i) : ' ';
            if (c == '@' && current.length() == 0) {
                skippingMention = true;
                continue;
            }
            if (skippingMention) {
                if (Character.isWhitespace(c)) {
                    skippingMention = false;
                }
                continue;
            }

            if (Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK) {
                current.append(Character.toLowerCase(c));
            } else if ((c == '\'' || c == '’') && current.length() > 0 && i + 1 < len && Character.isLetter(scrubbed.charAt(i + 1))) {
                current.append('\'');
            } else if (current.length() > 0) {
                addIfMeaningful(current.toString(), uniqueTokens);
                current.setLength(0);
            }
        }
        return uniqueTokens;
    }

    private static void addIfMeaningful(String raw, Set<String> out) {
        String token = raw;
        if (token.startsWith("'")) token = token.substring(1);
        if (token.endsWith("'")) token = token.substring(0, token.length() - 1);
        if (token.isEmpty()) return;

        // Ignore pure numbers (e.g. timestamps "12", "30", "2026").
        boolean hasLetter = false;
        boolean hasNonAsciiLetter = false;
        for (int i = 0, len = token.length(); i < len; i++) {
            char ch = token.charAt(i);
            if (Character.isLetter(ch)) {
                hasLetter = true;
                if (ch > 127) hasNonAsciiLetter = true;
            }
        }
        if (!hasLetter) return;
        if (STOP_WORDS.contains(token)) return;

        int minLen = hasNonAsciiLetter ? 2 : 3;
        if (token.length() < minLen && !SHORT_KEEP_TOKENS.contains(token)) {
            return;
        }
        if (token.length() > 28) return;

        out.add(token);
    }

    private static String normalizeForDedup(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    private static String[] parseQueryTerms(String query) {
        if (query == null) return new String[0];
        String trimmed = query.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) return new String[0];
        return trimmed.split("\\s+");
    }

    private static boolean matchesAllTerms(String lowerText, String[] terms) {
        for (String term : terms) {
            if (!lowerText.contains(term)) return false;
        }
        return true;
    }
}
