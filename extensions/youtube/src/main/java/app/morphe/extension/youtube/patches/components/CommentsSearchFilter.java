/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/3942
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */
package app.morphe.extension.youtube.patches.components;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.Pair;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.components.BufferAsciiStrings;
import app.morphe.extension.shared.patches.components.ContextInterface;
import app.morphe.extension.shared.patches.components.Filter;
import app.morphe.extension.shared.patches.components.StringFilterGroup;
import app.morphe.extension.shared.settings.BooleanSetting;
import app.morphe.extension.shared.settings.Setting;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.EngagementPanel;

/**
 * Filters comments by search/tag word, builds an accurate top-word chip bar
 * directly from Litho's decoded TextType spans, and connects PlaylistInlineTagsManager.
 * Compatible with both morphe_comment_search and legacy morphe_search_comments keys/resources.
 */
@SuppressWarnings("unused")
public final class CommentsSearchFilter extends Filter {

    public interface SectionListAccess {
        View patch_getListView();
        boolean patch_reload();
    }

    private static final class SectionListHolder {
        final WeakReference<SectionListAccess> ref;

        SectionListHolder(SectionListAccess access) {
            this.ref = new WeakReference<>(access);
        }
    }

    private static final class WordCount {
        final String word;
        final int count;

        WordCount(String word, int count) {
            this.word = word;
            this.count = count;
        }
    }

    private static final String SEARCH_BUTTON_TAG = "morphe_comment_search_button";
    private static final String WORD_TAG_BAR_TAG = "venom_comment_word_tag_bar";

    private static final String[] COMMENTS_PANEL_ID_PREFIXES = {
            "comment-item-section",
            "engagement-panel-comments-section",
            "post-comments-",
            "shorts-comments-panel"
    };

    private static final int ID_CLOSE_BUTTON =
            ResourceUtils.getIdentifier(ResourceType.ID, "close_button");

    @Nullable
    private static final BooleanSetting COMMENT_SEARCH_SETTING = resolveCommentSearchSetting();

    private static volatile List<String> searchTerms = Collections.emptyList();
    private static volatile String searchText = "";
    private static volatile String searchVideoId = "";

    private static final String COMMENT_THREAD_PATH = "comment_thread.eml";
    private static final int MIN_ID_LENGTH = 24;
    private static final int MAX_IDS_PER_COMMENT = 40;
    private static final int MAX_IDS = 4000;
    private static final int MAX_SESSION_COMMENTS = 400;

    private static final Pattern SEARCH_TERM_PATTERN = Pattern.compile("\"([^\"]*)\"|(\\S+)");
    // Same path depth as Morphe's CopyTextPatch: matches only actual comment body TextType spans.
    private static final Pattern COMMENT_TEXT_PATH_PATTERN =
            Pattern.compile("^(ContainerType\\|){7,}TextType\\|$");
    // \p{M} preserves Devanagari/Gurmukhi vowel signs (matras) inside words.
    private static final Pattern WORD_PATTERN = Pattern.compile("[\\p{L}][\\p{L}\\p{M}]{2,24}");
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+|www\\.\\S+");

    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            "the", "and", "for", "are", "but", "not", "you", "all", "can", "had", "her",
            "was", "one", "our", "out", "day", "get", "has", "him", "his", "how", "its",
            "may", "new", "now", "old", "see", "two", "way", "who", "did", "let", "put",
            "say", "she", "too", "use", "that", "this", "with", "from", "your", "have",
            "more", "will", "just", "like", "what", "when", "they", "them", "then", "some",
            "into", "only", "know", "time", "very", "much", "also", "even", "were", "been",
            "here", "there", "where", "which", "their", "about", "would", "could", "should",
            "because", "really", "people", "anyone", "everyone", "someone", "something",
            "nothing", "everything", "first", "second", "still", "after", "before", "other",
            "others", "every", "always", "never", "think", "thought", "make", "made", "making",
            "going", "being", "these", "those", "dont", "cant", "wont", "doesnt", "didnt",
            "isnt", "arent", "wasnt", "werent", "youre", "theyre", "thats", "whats", "ive",
            "good", "great", "nice", "best", "well", "back", "come", "came", "want", "need",
            "look", "feel", "take", "took", "give", "gave", "keep", "tell", "told", "said",
            "says", "many", "most", "such", "same", "than", "over", "under", "again", "ever",
            "video", "videos", "youtube", "channel", "watch", "watching", "watched", "comment",
            "comments", "reply", "replies", "read", "bro", "man", "guy", "guys", "lol", "lmao",
            // Hinglish
            "hai", "hain", "nahi", "nhi", "kya", "mein", "bhi", "aur", "tha", "thi", "kuch",
            "toh", "kar", "karo", "karna", "kiya", "koi", "woh", "yeh", "aap", "hum", "tum",
            "par", "sab", "abhi", "kaise", "kyun", "kyu", "hume", "mera", "meri", "mere",
            "tera", "teri", "tere", "uska", "uski", "unke", "iske", "liye", "wala", "wali",
            "wale", "raha", "rahi", "rahe", "hoga", "hogi", "hote", "hota", "hoti", "baat",
            "bahut", "bohot", "ekdum", "sirf", "phir", "agar", "lekin", "magar", "jaise",
            "waise", "kaha", "kahan", "yahan", "wahan", "jab", "tab", "tak", "yaar", "bhai",
            "bada", "chahiye", "aaj", "kal", "log", "sabhi", "kisi", "apna", "apne", "apni",
            // Hindi Devanagari
            "है", "हैं", "को", "के", "का", "की", "में", "से", "पर", "भी", "और", "ये", "यह",
            "वो", "वह", "नहीं", "क्या", "तो", "कर", "रहा", "रही", "रहे", "हो", "था", "थी",
            "थे", "एक", "ही", "इस", "उस", "ने", "लिए", "बहुत", "सब", "अब", "जब", "तक",
            "अगर", "लेकिन", "करके", "करना", "किया", "गया", "गई", "गए", "होता", "होती",
            "होते", "साथ", "बाद", "पहले", "आप", "हम", "तुम", "मेरा", "मेरी", "मेरे", "उनके",
            "इनके", "वाले", "वाला", "वाली", "देगा", "देगी", "भाई"
    ));

    private static final Object SESSION_LOCK = new Object();
    private static volatile String trackedVideoId = "";
    private static volatile String selectedWordTag = "";
    private static final Set<String> countedCommentKeys = new HashSet<>();
    private static final Map<String, Integer> sessionWordDocFreq = new HashMap<>();
    private static final AtomicBoolean uiRefreshScheduled = new AtomicBoolean(false);
    private static volatile WeakReference<View> activeCommentsPanelRef = new WeakReference<>(null);
    private static volatile WeakReference<View> activeSearchButtonRef = new WeakReference<>(null);

    private static final ThreadLocal<CommentDecision> lastComment = new ThreadLocal<>();
    private static final Map<String, CommentDecision> commentIds = Collections.synchronizedMap(
            Utils.createSizeRestrictedMap(MAX_IDS));
    private static final Map<View, SectionListHolder> sectionLists =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final CommentDecision AMBIGUOUS_ID =
            new CommentDecision("", Collections.emptyList(), false);

    private static final class CommentDecision {
        final String path;
        final List<String> terms;
        final boolean hidden;
        boolean hideReplies;

        CommentDecision(String path, List<String> terms, boolean hidden) {
            this.path = path;
            this.terms = terms;
            this.hidden = hidden;
            this.hideReplies = hidden;
        }
    }

    private final StringFilterGroup commentThread = new StringFilterGroup(
            COMMENT_SEARCH_SETTING,
            COMMENT_THREAD_PATH
    );

    private final StringFilterGroup commentReplies = new StringFilterGroup(
            COMMENT_SEARCH_SETTING,
            "repl"
    );

    public CommentsSearchFilter() {
        addPathCallbacks(commentThread, commentReplies);
    }

    @Nullable
    private static BooleanSetting resolveCommentSearchSetting() {
        try {
            // Ensure Settings.<clinit> has registered all keys before lookup.
            String unused = Settings.HIDE_GENERAL_ADS.key;
            Setting<?> setting = Setting.getSettingFromPath("morphe_comment_search");
            if (setting instanceof BooleanSetting bs) {
                return bs;
            }
            setting = Setting.getSettingFromPath("morphe_search_comments");
            if (setting instanceof BooleanSetting bs) {
                return bs;
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "resolveCommentSearchSetting failure: " + ex.getMessage());
        }
        return null;
    }

    private static boolean isCommentSearchEnabled() {
        return COMMENT_SEARCH_SETTING == null || COMMENT_SEARCH_SETTING.get();
    }

    private static String resolveStr(String primaryKey, String legacyKey, String fallback) {
        try {
            if (ResourceUtils.getIdentifier(ResourceType.STRING, primaryKey) != 0) {
                return str(primaryKey);
            }
            if (ResourceUtils.getIdentifier(ResourceType.STRING, legacyKey) != 0) {
                return str(legacyKey);
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /**
     * Injection point from hookLithoSpannableString.
     * Captures 100% pure decoded comment bodies and Watch Later row signals.
     */
    public static CharSequence onLithoTextLoaded(ContextInterface contextInterface, CharSequence text) {
        try {
            if (text == null || contextInterface == null || !isCommentSearchEnabled()) {
                return text;
            }
            String trimmed = text.toString().trim();
            if (trimmed.length() < 3) {
                return text;
            }
            StringBuilder path = contextInterface.patch_getPathBuilder();
            if (path == null || path.length() == 0) {
                return text;
            }

            if (isCommentBodyPath(path)) {
                recordRealCommentBody(trimmed);
            } else if (Utils.startsWith(path, "swipeable_row.eml")
                    && path.indexOf("lockup_metadata.eml") >= 0) {
                PlaylistInlineTagsManager.onLithoPlaylistText(trimmed);
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "onLithoTextLoaded failure: " + ex.getMessage());
        }
        return text;
    }

    private static boolean isCommentBodyPath(StringBuilder path) {
        final int commentStart = path.lastIndexOf("|comment.e");
        if (commentStart < 0) {
            return false;
        }
        final int nameEnd = path.indexOf("|", commentStart + 1);
        final int hashEnd = nameEnd < 0 ? -1 : path.indexOf("|", nameEnd + 1);
        return hashEnd >= 0 && COMMENT_TEXT_PATH_PATTERN.matcher(path.substring(hashEnd + 1)).matches();
    }

    @Override
    public boolean isFiltered(ContextInterface contextInterface,
                              String identifier,
                              String accessibility,
                              CharSequence path,
                              byte[] buffer,
                              BufferAsciiStrings asciiStrings,
                              StringFilterGroup matchedGroup,
                              FilterContentType contentType,
                              int contentIndex) {
        List<String> terms = searchTerms;
        if (terms.isEmpty() || !isSearchForCurrentVideo()) {
            return false;
        }

        if (matchedGroup == commentReplies) {
            if (Utils.contains(path, COMMENT_THREAD_PATH)) {
                return false;
            }
            return isRepliesHidden(path, buffer, terms, lastComment.get());
        }

        CommentDecision last = lastComment.get();
        if (last != null
                && last.terms == terms
                && path.length() > last.path.length()
                && Utils.startsWith(path, last.path)) {
            return last.hidden;
        }

        if (buffer.length == 0) {
            return false;
        }

        String searchableText = foldCase(new String(buffer, StandardCharsets.UTF_8));
        final boolean hidden = !containsAllTerms(searchableText, terms);
        String commentPath = path.toString();
        CommentDecision decision = new CommentDecision(commentPath, terms, hidden);
        lastComment.set(decision);
        rememberIds(buffer, decision);

        Logger.printDebug(() -> (hidden ? "Hiding comment: " : "Showing comment: ") + commentPath);
        return hidden;
    }

    private static void ensureCurrentVideoSession() {
        String currentVideoId = VideoInformation.getVideoId();
        if (currentVideoId == null || currentVideoId.isEmpty()) {
            return;
        }
        synchronized (SESSION_LOCK) {
            if (!currentVideoId.equals(trackedVideoId)) {
                trackedVideoId = currentVideoId;
                selectedWordTag = "";
                countedCommentKeys.clear();
                sessionWordDocFreq.clear();
            }
        }
    }

    private static void recordRealCommentBody(String body) {
        try {
            ensureCurrentVideoSession();
            String cleaned = URL_PATTERN.matcher(foldCase(body)).replaceAll(" ");
            Set<String> uniqueWords = new HashSet<>();
            Matcher m = WORD_PATTERN.matcher(cleaned);
            while (m.find()) {
                String word = m.group();
                if (!STOP_WORDS.contains(word)) {
                    uniqueWords.add(word);
                }
            }
            if (uniqueWords.isEmpty()) {
                return;
            }

            boolean updated = false;
            synchronized (SESSION_LOCK) {
                if (countedCommentKeys.size() >= MAX_SESSION_COMMENTS) {
                    return;
                }
                if (!countedCommentKeys.add(body)) {
                    return;
                }
                for (String w : uniqueWords) {
                    Integer prev = sessionWordDocFreq.get(w);
                    sessionWordDocFreq.put(w, prev == null ? 1 : prev + 1);
                }
                updated = true;
            }

            if (updated) {
                scheduleTopTagBarRefresh();
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "recordRealCommentBody failure: " + ex.getMessage());
        }
    }

    private static void scheduleTopTagBarRefresh() {
        if (!uiRefreshScheduled.compareAndSet(false, true)) {
            return;
        }
        Utils.runOnMainThreadDelayed(() -> {
            uiRefreshScheduled.set(false);
            View panel = activeCommentsPanelRef.get();
            View searchBtn = activeSearchButtonRef.get();
            if (panel != null && panel.isShown()) {
                renderTopWordTagStrip(panel, searchBtn);
            }
        }, 250L);
    }

    private static WordCount[] getTopUsedWords(int maxCount) {
        List<WordCount> entries = new ArrayList<>();
        synchronized (SESSION_LOCK) {
            if (sessionWordDocFreq.isEmpty()) {
                return new WordCount[0];
            }
            for (Map.Entry<String, Integer> e : sessionWordDocFreq.entrySet()) {
                Integer count = e.getValue();
                if (count != null && count >= 2) {
                    entries.add(new WordCount(e.getKey(), count));
                }
            }
        }

        entries.sort((a, b) -> Integer.compare(b.count, a.count));
        int limit = Math.min(maxCount, entries.size());
        WordCount[] top = new WordCount[limit];
        for (int i = 0; i < limit; i++) {
            top[i] = entries.get(i);
        }
        return top;
    }

    private static void renderTopWordTagStrip(View panel, @Nullable View searchButton) {
        try {
            View closeButton = panel.findViewById(ID_CLOSE_BUTTON);
            if (closeButton == null || !(closeButton.getParent() instanceof ViewGroup header)) {
                return;
            }
            ViewParent headerParentObj = header.getParent();
            if (!(headerParentObj instanceof ViewGroup headerParent)) {
                return;
            }

            LinearLayout verticalContainer;
            if (headerParent instanceof LinearLayout ll && ll.getOrientation() == LinearLayout.VERTICAL) {
                verticalContainer = ll;
            } else {
                int headerIndex = headerParent.indexOfChild(header);
                ViewGroup.LayoutParams headerLp = header.getLayoutParams();
                headerParent.removeView(header);

                verticalContainer = new LinearLayout(header.getContext());
                verticalContainer.setOrientation(LinearLayout.VERTICAL);
                verticalContainer.addView(header, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                headerParent.addView(verticalContainer, headerIndex, headerLp);
            }

            HorizontalScrollView tagBar = verticalContainer.findViewWithTag(WORD_TAG_BAR_TAG);
            final boolean isCommentsPanel = Utils.startsWithAny(
                    EngagementPanel.getLastOpenedPanelId(), COMMENTS_PANEL_ID_PREFIXES);

            if (!isCommentsPanel) {
                if (tagBar != null) {
                    tagBar.setVisibility(View.GONE);
                }
                return;
            }

            WordCount[] topWords = getTopUsedWords(15);
            if (topWords.length == 0) {
                if (tagBar != null) {
                    tagBar.setVisibility(View.GONE);
                }
                return;
            }

            Context context = verticalContainer.getContext();
            if (tagBar == null) {
                tagBar = new HorizontalScrollView(context);
                tagBar.setTag(WORD_TAG_BAR_TAG);
                tagBar.setHorizontalScrollBarEnabled(false);
                int headerIdx = verticalContainer.indexOfChild(header);
                verticalContainer.addView(tagBar, headerIdx + 1, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            tagBar.setVisibility(View.VISIBLE);
            tagBar.removeAllViews();

            LinearLayout pillsRow = new LinearLayout(context);
            pillsRow.setOrientation(LinearLayout.HORIZONTAL);
            int padH = dp(context, 12);
            int padV = dp(context, 6);
            pillsRow.setPadding(padH, padV, padH, padV);

            boolean isDarkMode = Utils.isDarkModeEnabled();
            if (isSearching()) {
                pillsRow.addView(createWordChip(context, "All", 0, false, isDarkMode, v -> {
                    selectedWordTag = "";
                    setSearch("");
                    if (searchButton != null) {
                        updateSearchButtonIcon(searchButton);
                        if (!reloadPanelList(searchButton)) {
                            Utils.showSnackbarLong(resolveStr(
                                    "morphe_comment_search_cleared",
                                    "morphe_search_comments_cleared",
                                    "Search cleared"));
                        }
                    }
                    renderTopWordTagStrip(panel, searchButton);
                }));
            }

            for (WordCount entry : topWords) {
                final String word = entry.word;
                final int count = entry.count;
                final boolean isSelected = word.equalsIgnoreCase(selectedWordTag) && isSearching();

                pillsRow.addView(createWordChip(context, word, count, isSelected, isDarkMode, v -> {
                    if (word.equalsIgnoreCase(selectedWordTag) && isSearching()) {
                        selectedWordTag = "";
                        setSearch("");
                    } else {
                        selectedWordTag = word;
                        setSearch(word);
                    }
                    if (searchButton != null) {
                        updateSearchButtonIcon(searchButton);
                        if (!reloadPanelList(searchButton)) {
                            Utils.showSnackbarLong(!isSearching()
                                    ? resolveStr("morphe_comment_search_cleared",
                                            "morphe_search_comments_cleared",
                                            "Search cleared")
                                    : resolveStr("morphe_comment_search_applied",
                                            "morphe_search_comments_applied",
                                            "Search applied"));
                        }
                    }
                    renderTopWordTagStrip(panel, searchButton);
                }));
            }

            tagBar.addView(pillsRow);
        } catch (Exception ex) {
            Logger.printDebug(() -> "renderTopWordTagStrip failure: " + ex.getMessage());
        }
    }

    private static View createWordChip(Context context,
                                       String word,
                                       int count,
                                       boolean isSelected,
                                       boolean isDarkMode,
                                       View.OnClickListener onClick) {
        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(dp(context, 32));
        pill.setPadding(dp(context, 12), dp(context, 6), dp(context, 10), dp(context, 6));

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(context, 8));
        if (isSelected) {
            pillBg.setColor(isDarkMode ? Color.WHITE : Color.parseColor("#0F0F0F"));
        } else {
            pillBg.setColor(isDarkMode ? Color.parseColor("#272727") : Color.parseColor("#F2F2F2"));
        }
        pill.setBackground(pillBg);

        String displayWord = Character.toUpperCase(word.charAt(0)) + word.substring(1);
        TextView wordView = new TextView(context);
        wordView.setText(displayWord);
        wordView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        wordView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        wordView.setTextColor(isSelected
                ? (isDarkMode ? Color.parseColor("#0F0F0F") : Color.WHITE)
                : (isDarkMode ? Color.parseColor("#F1F1F1") : Color.parseColor("#0F0F0F")));
        pill.addView(wordView);

        if (count > 0) {
            TextView countView = new TextView(context);
            countView.setText(String.valueOf(count));
            countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            countView.setTextColor(isSelected
                    ? (isDarkMode ? Color.parseColor("#3F3F3F") : Color.parseColor("#DDDDDD"))
                    : (isDarkMode ? Color.parseColor("#AAAAAA") : Color.parseColor("#606060")));

            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.setMarginStart(dp(context, 6));
            countView.setLayoutParams(badgeLp);
            pill.addView(countView);
        }

        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.setMarginEnd(dp(context, 8));
        pill.setLayoutParams(pillLp);

        pill.setOnClickListener(onClick);
        return pill;
    }

    private static int dp(Context context, int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }

    private static boolean isRepliesHidden(CharSequence path, byte[] buffer,
                                           List<String> terms, @Nullable CommentDecision last) {
        CommentDecision comment = findCommentOfReplies(buffer, terms);
        if (comment == null) {
            if (last == null || last.terms != terms || !last.hideReplies) {
                return false;
            }
            comment = last;
        } else if (!comment.hidden) {
            return false;
        }
        comment.hideReplies = false;
        String repliesPath = path.toString();
        Logger.printDebug(() -> "Hiding replies of hidden comment: " + repliesPath);
        return true;
    }

    @Nullable
    private static CommentDecision findCommentOfReplies(byte[] buffer, List<String> terms) {
        CommentDecision hiddenComment = null;
        for (String id : findIds(buffer)) {
            CommentDecision decision = commentIds.get(id);
            if (decision == null || decision == AMBIGUOUS_ID || decision.terms != terms) {
                continue;
            }
            if (!decision.hidden) {
                return decision;
            }
            hiddenComment = decision;
        }
        return hiddenComment;
    }

    private static void rememberIds(byte[] buffer, CommentDecision decision) {
        List<String> ids = findIds(buffer);
        synchronized (commentIds) {
            for (String id : ids) {
                CommentDecision existing = commentIds.get(id);
                if (existing == AMBIGUOUS_ID) {
                    continue;
                }
                if (existing == null || existing.terms != decision.terms
                        || existing.hidden == decision.hidden) {
                    commentIds.put(id, decision);
                } else {
                    commentIds.put(id, AMBIGUOUS_ID);
                }
            }
        }
    }

    private static List<String> findIds(byte[] buffer) {
        List<String> ids = new ArrayList<>();
        int start = -1;
        for (int i = 0, length = buffer.length; i <= length; i++) {
            if (i < length && isIdCharacter(buffer[i])) {
                if (start < 0) start = i;
                continue;
            }
            if (start >= 0) {
                if (i - start >= MIN_ID_LENGTH) {
                    ids.add(new String(buffer, start, i - start, StandardCharsets.US_ASCII));
                    if (ids.size() >= MAX_IDS_PER_COMMENT) break;
                }
                start = -1;
            }
        }
        return ids;
    }

    private static boolean isIdCharacter(byte b) {
        return (b >= 'A' && b <= 'Z')
                || (b >= 'a' && b <= 'z')
                || (b >= '0' && b <= '9')
                || b == '-' || b == '_';
    }

    private static boolean containsAllTerms(String text, List<String> terms) {
        for (String term : terms) {
            if (!text.contains(term)) {
                return false;
            }
        }
        return true;
    }

    private static String foldCase(String text) {
        return text.toLowerCase(Locale.ROOT)
                .replace("\u0307", "")
                .replace('\u0131', 'i');
    }

    private static List<String> parseSearch(String text) {
        List<String> terms = new ArrayList<>();
        Matcher matcher = SEARCH_TERM_PATTERN.matcher(foldCase(text));
        while (matcher.find()) {
            String phrase = matcher.group(1);
            String term = phrase != null
                    ? phrase.trim().replaceAll("\\s+", " ")
                    : matcher.group(2).replace("\"", "");
            if (!term.isEmpty()) {
                terms.add(term);
            }
        }
        return terms;
    }

    private static boolean isSearchForCurrentVideo() {
        return searchVideoId.equals(VideoInformation.getVideoId());
    }

    private static boolean isSearching() {
        return !searchTerms.isEmpty() && isSearchForCurrentVideo();
    }

    private static void setSearch(String text) {
        text = text.trim();
        List<String> terms = parseSearch(text);
        searchVideoId = VideoInformation.getVideoId();
        searchText = text;
        searchTerms = Collections.unmodifiableList(terms);
        commentIds.clear();
        Logger.printDebug(() -> "Comments search: " + terms);
    }

    public static void onSectionListCreated(SectionListAccess sectionList) {
        try {
            View listView = sectionList.patch_getListView();
            if (listView != null && isCommentSearchEnabled()) {
                sectionLists.put(listView, new SectionListHolder(sectionList));
                PlaylistInlineTagsManager.attach(listView);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "onSectionListCreated failure", ex);
        }
    }

    private static boolean reloadPanelList(View searchButton) {
        SectionListAccess sectionList = findPanelList(searchButton);
        if (sectionList == null) {
            Logger.printDebug(() -> "Panel list not found");
            return false;
        }
        return sectionList.patch_reload();
    }

    @Nullable
    private static SectionListAccess findPanelList(View view) {
        List<ViewParent> ancestors = new ArrayList<>();
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            ancestors.add(parent);
        }
        SectionListAccess closestList = null;
        int closestDistance = Integer.MAX_VALUE;
        synchronized (sectionLists) {
            for (View listView : sectionLists.keySet()) {
                SectionListHolder holder = sectionLists.get(listView);
                SectionListAccess sectionList = holder != null ? holder.ref.get() : null;
                if (sectionList == null || !listView.isShown()) {
                    continue;
                }
                for (ViewParent parent = listView.getParent(); parent != null; parent = parent.getParent()) {
                    final int distance = ancestors.indexOf(parent);
                    if (distance >= 0) {
                        if (distance < closestDistance) {
                            closestDistance = distance;
                            closestList = sectionList;
                        }
                        break;
                    }
                }
            }
        }
        return closestList;
    }

    public static void onPanelHeaderSetUp(View panel) {
        if (panel == null || !isCommentSearchEnabled() || ID_CLOSE_BUTTON == 0) {
            return;
        }
        panel.post(() -> {
            try {
                updateSearchButton(panel);
            } catch (Exception ex) {
                Logger.printException(() -> "updateSearchButton failure", ex);
            }
        });
    }

    private static void updateSearchButton(View panel) {
        View closeButton = panel.findViewById(ID_CLOSE_BUTTON);
        if (closeButton == null || !(closeButton.getParent() instanceof ViewGroup header)) {
            Logger.printDebug(() -> "Panel close button not found");
            return;
        }
        View searchButton = header.findViewWithTag(SEARCH_BUTTON_TAG);
        if (searchButton == null) {
            searchButton = createSearchButton(header, closeButton);
            if (searchButton == null) {
                return;
            }
        }

        final boolean isCommentsPanel = Utils.startsWithAny(
                EngagementPanel.getLastOpenedPanelId(), COMMENTS_PANEL_ID_PREFIXES);
        searchButton.setVisibility(isCommentsPanel ? View.VISIBLE : View.GONE);

        if (isCommentsPanel) {
            ensureCurrentVideoSession();
            activeCommentsPanelRef = new WeakReference<>(panel);
            activeSearchButtonRef = new WeakReference<>(searchButton);
            updateSearchButtonIcon(searchButton);
            renderTopWordTagStrip(panel, searchButton);
        } else {
            renderTopWordTagStrip(panel, null);
        }
    }

    @Nullable
    private static View createSearchButton(ViewGroup header, View closeButton) {
        Context context = header.getContext();
        Drawable icon = ResourceUtils.getDrawable("morphe_comment_search_button");
        if (icon == null) {
            icon = ResourceUtils.getDrawable("morphe_search_comments_button");
        }
        if (icon == null) {
            Logger.printException(() -> "Comment search drawable not found");
            return null;
        }

        ViewGroup.LayoutParams params;
        if (header instanceof LinearLayout) {
            LinearLayout.LayoutParams linearParams =
                    new LinearLayout.LayoutParams(Dim.dp48, Dim.dp48);
            linearParams.gravity = Gravity.CENTER_VERTICAL;
            params = linearParams;
        } else if (header instanceof RelativeLayout && closeButton.getId() != View.NO_ID) {
            RelativeLayout.LayoutParams relativeParams =
                    new RelativeLayout.LayoutParams(Dim.dp48, Dim.dp48);
            relativeParams.addRule(RelativeLayout.START_OF, closeButton.getId());
            relativeParams.addRule(RelativeLayout.CENTER_VERTICAL);
            params = relativeParams;
        } else {
            Logger.printDebug(() -> "Unsupported panel header layout: " + header.getClass().getName());
            return null;
        }

        FrameLayout button = new FrameLayout(context);
        button.setTag(SEARCH_BUTTON_TAG);
        button.setContentDescription(resolveStr(
                "morphe_comment_search_dialog_title",
                "morphe_search_comments_dialog_title",
                "Search comments"));
        button.setClickable(true);
        button.setFocusable(true);

        ImageView iconView = new ImageView(context);
        iconView.setImageDrawable(icon.mutate());
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.addView(iconView, new FrameLayout.LayoutParams(Dim.dp24, Dim.dp24, Gravity.CENTER));
        button.setOnClickListener(view -> showSearchDialog(view.getContext(), view));

        header.addView(button, Math.max(header.indexOfChild(closeButton), 0), params);
        return button;
    }

    private static void updateSearchButtonIcon(View searchButton) {
        if (searchButton instanceof ViewGroup group && group.getChildAt(0) instanceof ImageView iconView) {
            Drawable icon = iconView.getDrawable();
            if (icon != null) {
                icon.setTint(ThemeUtils.getAppForegroundColor());
            }
            iconView.setImageLevel(isSearching() ? 1 : 0);
        }
    }

    private static void showSearchDialog(Context context, View searchButton) {
        try {
            EditText editText = CustomDialog.createEditText(context);
            editText.setHint(resolveStr(
                    "morphe_comment_search_hint",
                    "morphe_search_comments_hint",
                    "Words to search for"));
            editText.setSingleLine(true);
            editText.setInputType(InputType.TYPE_CLASS_TEXT);

            String text = isSearching() ? searchText : "";
            editText.setText(text);
            editText.setSelection(text.length());

            Pair<Dialog, LinearLayout> dialogPair = CustomDialog.create(
                    context,
                    resolveStr("morphe_comment_search_dialog_title",
                            "morphe_search_comments_dialog_title",
                            "Search comments"),
                    null,
                    editText,
                    resolveStr("morphe_comment_search_search",
                            "morphe_search_comments_search",
                            "Search"),
                    () -> {
                        String newText = editText.getText().toString();
                        selectedWordTag = newText.trim();
                        setSearch(newText);
                        updateSearchButtonIcon(searchButton);
                        View panel = activeCommentsPanelRef.get();
                        if (panel != null) {
                            renderTopWordTagStrip(panel, searchButton);
                        }
                        if (!reloadPanelList(searchButton)) {
                            Utils.showSnackbarLong(!isSearching()
                                    ? resolveStr("morphe_comment_search_cleared",
                                            "morphe_search_comments_cleared",
                                            "Search cleared")
                                    : resolveStr("morphe_comment_search_applied",
                                            "morphe_search_comments_applied",
                                            "Search applied"));
                        }
                    },
                    () -> {},
                    resolveStr("morphe_comment_search_clear",
                            "morphe_search_comments_clear",
                            "Clear"),
                    () -> {
                        selectedWordTag = "";
                        setSearch("");
                        updateSearchButtonIcon(searchButton);
                        View panel = activeCommentsPanelRef.get();
                        if (panel != null) {
                            renderTopWordTagStrip(panel, searchButton);
                        }
                        if (!reloadPanelList(searchButton)) {
                            Utils.showSnackbarLong(resolveStr(
                                    "morphe_comment_search_cleared",
                                    "morphe_search_comments_cleared",
                                    "Search cleared"));
                        }
                    },
                    true
            );

            Dialog dialog = dialogPair.first;
            Window window = dialog.getWindow();
            if (window != null) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            }
            editText.requestFocus();
            dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "showSearchDialog failure", ex);
        }
    }
}
