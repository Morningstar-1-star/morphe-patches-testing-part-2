/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/3942
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.components;

import static app.morphe.extension.shared.StringRef.str;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import androidx.annotation.Nullable;

import com.google.protobuf.InvalidProtocolBufferException;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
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
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.innertube.ElementTexts.CommentData;
import app.morphe.extension.youtube.innertube.ElementTexts.Element;
import app.morphe.extension.youtube.innertube.ElementTexts.ElementModel;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsSheet;
import app.morphe.extension.youtube.patches.utils.SearchDialog;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.EngagementPanel;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * Shows only the comments that contain the searched words, and passively indexes loaded
 * comment threads via {@link Element} protobufs so users can browse the most-discussed word tags
 * without global text-span hooks or header reparenting.
 */
@SuppressWarnings("unused")
public final class CommentsSearchFilter extends Filter {

    /**
     * Added during patching to the controller of section lists, such as the list of the comments panel.
     */
    public interface SectionListAccess {
        View patch_getListView();

        /**
         * Reloads the list as when its sort order is changed, if the list can be reloaded.
         *
         * @return If the list is reloaded.
         */
        boolean patch_reload();
    }

    private static final String SEARCH_BUTTON_TAG = "morphe_comment_search_button";
    private static final String TAGS_BUTTON_TAG = "morphe_comment_tags_button";

    /**
     * Start of the ids of the comments panels of videos, posts and Shorts.
     */
    private static final String[] COMMENTS_PANEL_ID_PREFIXES = {
            "comment-item-section",
            "engagement-panel-comments-section",
            "post-comments-",
            "shorts-comments-panel"
    };

    private static final int ID_CLOSE_BUTTON =
            ResourceUtils.getIdentifier(ResourceType.ID, "close_button");

    private static volatile List<String> searchTerms = Collections.emptyList();
    private static volatile String searchText = "";
    private static volatile String searchVideoId = "";

    private static final String COMMENT_THREAD_PATH = "comment_thread.eml";

    private static final int MIN_ID_LENGTH = 24;
    private static final int MAX_IDS_PER_COMMENT = 40;
    private static final int MAX_IDS = 4000;

    private static final Pattern SEARCH_TERM_PATTERN = Pattern.compile("\"([^\"]*)\"|(\\S+)");

    private static final ThreadLocal<CommentDecision> lastComment = new ThreadLocal<>();
    private static final ThreadLocal<String> lastIndexedCommentPath = new ThreadLocal<>();

    private static final Map<String, CommentDecision> commentIds = Collections.synchronizedMap(
            Utils.createSizeRestrictedMap(MAX_IDS));

    private static final Map<View, WeakReference<SectionListAccess>> sectionLists =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final CommentDecision AMBIGUOUS_ID = new CommentDecision("", Collections.emptyList(), false);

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
            Settings.COMMENT_SEARCH,
            COMMENT_THREAD_PATH
    );

    private final StringFilterGroup commentReplies = new StringFilterGroup(
            Settings.COMMENT_SEARCH,
            "repl"
    );

    public CommentsSearchFilter() {
        addPathCallbacks(commentThread, commentReplies);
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
        if (matchedGroup == commentThread && buffer.length > 0 && Settings.COMMENT_TAGS.get()) {
            recordCommentForTags(path, buffer);
        }

        List<String> terms = searchTerms;
        if (terms.isEmpty() || !isSearchForCurrentVideo()) {
            return false;
        }

        CommentDecision last = lastComment.get();

        if (matchedGroup == commentReplies) {
            if (Utils.contains(path, COMMENT_THREAD_PATH)) {
                return false; // Part of a comment.
            }
            return isRepliesHidden(path, buffer, terms, last);
        }

        if (last != null && last.terms == terms
                && path.length() > last.path.length() && Utils.startsWith(path, last.path)) {
            // Inner component of the comment that was already searched.
            return last.hidden;
        }

        if (buffer.length == 0) {
            return false;
        }

        String text = foldCase(new String(buffer, StandardCharsets.UTF_8));
        final boolean hidden = !containsAllTerms(text, terms);
        String commentPath = path.toString();
        CommentDecision decision = new CommentDecision(commentPath, terms, hidden);
        lastComment.set(decision);
        rememberIds(buffer, decision);
        Logger.printDebug(() -> (hidden ? "Hiding comment: " : "Showing comment: ") + commentPath);
        return hidden;
    }

    private static void recordCommentForTags(CharSequence path, byte[] buffer) {
        String lastPath = lastIndexedCommentPath.get();
        if (lastPath != null && path.length() > lastPath.length() && Utils.startsWith(path, lastPath)) {
            // Inner component of an already-indexed comment thread.
            return;
        }

        try {
            Element element = Element.parseFrom(buffer);
            ElementModel model = element.getType().getComponentType().getModel();
            if (!model.hasCommentModel()) {
                return;
            }
            CommentData comment = model.getCommentModel().getData();
            String body = comment.getProperties().getContent().getContent();
            if (body == null || body.isEmpty()) {
                return;
            }
            String author = comment.getAuthor().getDisplayName();
            lastIndexedCommentPath.set(path.toString());
            CommentTagsIndex.getInstance().recordComment(resolveCommentScopeId(), author, body);
        } catch (InvalidProtocolBufferException | IllegalArgumentException ex) {
            Logger.printDebug(() -> "Could not parse comment proto for tags: " + ex.getMessage());
        } catch (Exception ex) {
            Logger.printException(() -> "recordCommentForTags failure", ex);
        }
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
                .replace("̇", "")
                .replace('ı', 'i');
    }

    private static List<String> parseSearch(String text) {
        List<String> terms = new ArrayList<>();
        Matcher matcher = SEARCH_TERM_PATTERN.matcher(foldCase(text));
        while (matcher.find()) {
            String phrase = matcher.group(1);
            String term = phrase != null
                    ? phrase.trim().replaceAll("\\s+", " ")
                    : Objects.requireNonNull(matcher.group(2)).replace("\"", "");
            if (!term.isEmpty()) {
                terms.add(term);
            }
        }
        return terms;
    }

    private static String resolveCommentScopeId() {
        String panelId = EngagementPanel.getLastOpenedPanelId();
        if (panelId != null && panelId.startsWith("post-comments-")) {
            return panelId;
        }
        String videoId = VideoInformation.getVideoId();
        if (videoId != null && !videoId.isEmpty()) {
            return videoId;
        }
        return panelId != null ? "panel:" + panelId : "global";
    }

    private static boolean isSearchForCurrentVideo() {
        return searchVideoId.equals(resolveCommentScopeId());
    }

    private static boolean isSearching() {
        return !searchTerms.isEmpty() && isSearchForCurrentVideo();
    }

    private static void setSearch(String text) {
        text = text.trim();
        List<String> terms = parseSearch(text);

        searchVideoId = resolveCommentScopeId();
        searchText = text;
        searchTerms = Collections.unmodifiableList(terms);
        commentIds.clear();
        Logger.printDebug(() -> "Comments search: " + terms);
    }

    /**
     * Injection point.
     * Called when the controller of a section list is created.
     */
    public static void onSectionListCreated(SectionListAccess sectionList) {
        if (!Settings.COMMENT_SEARCH.get()) {
            return;
        }

        try {
            View listView = sectionList.patch_getListView();
            if (listView != null) {
                sectionLists.put(listView, new WeakReference<>(sectionList));
            }
        } catch (Exception ex) {
            Logger.printException(() -> "onSectionListCreated failure", ex);
        }
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private static boolean reloadPanelList(View anchorButton) {
        SectionListAccess sectionList = findPanelList(anchorButton);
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
            for (Map.Entry<View, WeakReference<SectionListAccess>> entry : sectionLists.entrySet()) {
                View listView = entry.getKey();
                SectionListAccess sectionList = entry.getValue().get();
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

    /**
     * Injection point.
     * Called on the main thread when the header of an engagement panel is set up.
     * Non-destructive: inserts buttons directly inside {@code header} without reparenting it.
     */
    public static void onPanelHeaderSetUp(View panel) {
        if (panel == null || !Settings.COMMENT_SEARCH.get() || ID_CLOSE_BUTTON == 0) {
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

    private static boolean isActivePanelComments() {
        if (Utils.startsWithAny(EngagementPanel.getLastOpenedPanelId(), COMMENTS_PANEL_ID_PREFIXES)) {
            return true;
        }
        return ShortsPlayerState.isOpen()
                && Utils.startsWithAny(EngagementPanel.getLastOpenedShortsPanelId(), COMMENTS_PANEL_ID_PREFIXES);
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

        final boolean isCommentsPanel = isActivePanelComments();
        searchButton.setVisibility(isCommentsPanel ? View.VISIBLE : View.GONE);
        if (isCommentsPanel) {
            updateSearchButtonIcon(searchButton);
        }

        updateTagsButton(header, searchButton, isCommentsPanel);
    }

    @Nullable
    private static View createSearchButton(ViewGroup header, View closeButton) {
        Context context = header.getContext();
        Drawable icon = ResourceUtils.getDrawable("morphe_comment_search_button");
        if (icon == null) {
            Logger.printException(() -> "Comment search drawable not found");
            return null;
        }

        ViewGroup.LayoutParams params;
        if (header instanceof LinearLayout) {
            LinearLayout.LayoutParams linearParams = new LinearLayout.LayoutParams(Dim.dp48, Dim.dp48);
            linearParams.gravity = Gravity.CENTER_VERTICAL;
            params = linearParams;
        } else if (header instanceof RelativeLayout && closeButton.getId() != View.NO_ID) {
            RelativeLayout.LayoutParams relativeParams = new RelativeLayout.LayoutParams(Dim.dp48, Dim.dp48);
            relativeParams.addRule(RelativeLayout.START_OF, closeButton.getId());
            relativeParams.addRule(RelativeLayout.CENTER_VERTICAL);
            params = relativeParams;
        } else {
            Logger.printDebug(() -> "Unsupported panel header layout: " + header.getClass().getName());
            return null;
        }

        FrameLayout button = new FrameLayout(context);
        button.setTag(SEARCH_BUTTON_TAG);
        button.setId(View.generateViewId());
        button.setContentDescription(str("morphe_comment_search_dialog_title"));
        button.setClickable(true);
        button.setFocusable(true);

        ImageView iconView = new ImageView(context);
        iconView.setImageDrawable(icon.mutate());
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.addView(iconView, new FrameLayout.LayoutParams(Dim.dp24, Dim.dp24, Gravity.CENTER));
        button.setOnClickListener(view -> showSearchDialog(view.getContext(), view));
        button.setOnLongClickListener(view -> {
            if (Settings.COMMENT_TAGS.get()) {
                openTagsSheet(view.getContext(), view);
                return true;
            }
            return false;
        });

        header.addView(button, Math.max(header.indexOfChild(closeButton), 0), params);
        return button;
    }

    private static void updateTagsButton(ViewGroup header, View searchButton, boolean isCommentsPanel) {
        View tagsButton = header.findViewWithTag(TAGS_BUTTON_TAG);
        if (!Settings.COMMENT_TAGS.get()) {
            if (tagsButton != null) {
                tagsButton.setVisibility(View.GONE);
            }
            return;
        }

        if (tagsButton == null) {
            tagsButton = createTagsButton(header, searchButton);
            if (tagsButton == null) {
                return;
            }
        }

        tagsButton.setVisibility(isCommentsPanel ? View.VISIBLE : View.GONE);
        if (isCommentsPanel && tagsButton instanceof ViewGroup group
                && group.getChildAt(0) instanceof ImageView iconView
                && iconView.getDrawable() != null) {
            iconView.getDrawable().setTint(ThemeUtils.getAppForegroundColor());
        }
    }

    @Nullable
    private static View createTagsButton(ViewGroup header, View searchButton) {
        Context context = header.getContext();
        Drawable icon = ResourceUtils.getDrawable("morphe_comment_tags_button");
        if (icon == null) {
            Logger.printDebug(() -> "Comment tags drawable not found");
            return null;
        }

        ViewGroup.LayoutParams params;
        if (header instanceof LinearLayout) {
            LinearLayout.LayoutParams linearParams = new LinearLayout.LayoutParams(Dim.dp48, Dim.dp48);
            linearParams.gravity = Gravity.CENTER_VERTICAL;
            params = linearParams;
        } else if (header instanceof RelativeLayout) {
            if (searchButton.getId() == View.NO_ID) {
                searchButton.setId(View.generateViewId());
            }
            RelativeLayout.LayoutParams relativeParams = new RelativeLayout.LayoutParams(Dim.dp48, Dim.dp48);
            relativeParams.addRule(RelativeLayout.START_OF, searchButton.getId());
            relativeParams.addRule(RelativeLayout.CENTER_VERTICAL);
            params = relativeParams;
        } else {
            return null;
        }

        FrameLayout button = new FrameLayout(context);
        button.setTag(TAGS_BUTTON_TAG);
        button.setContentDescription(str("morphe_comment_tags_sheet_title"));
        button.setClickable(true);
        button.setFocusable(true);

        ImageView iconView = new ImageView(context);
        iconView.setImageDrawable(icon.mutate());
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.addView(iconView, new FrameLayout.LayoutParams(Dim.dp24, Dim.dp24, Gravity.CENTER));
        button.setOnClickListener(view -> openTagsSheet(view.getContext(), searchButton));

        header.addView(button, Math.max(header.indexOfChild(searchButton), 0), params);
        return button;
    }

    private static void openTagsSheet(Context context, View searchButton) {
        CommentTagsSheet.show(
                context,
                resolveCommentScopeId(),
                isSearching() ? searchText : "",
                query -> applyFilterAndReload(searchButton, query)
        );
    }

    private static void applyFilterAndReload(View searchButton, String newText) {
        setSearch(newText);
        updateSearchButtonIcon(searchButton);
        if (!reloadPanelList(searchButton)) {
            Utils.showSnackbarLong(str(!isSearching()
                    ? "morphe_comment_search_cleared"
                    : "morphe_comment_search_applied"));
        }
    }

    private static void updateSearchButtonIcon(View searchButton) {
        if (searchButton instanceof ViewGroup group && group.getChildAt(0) instanceof ImageView iconView) {
            Drawable icon = iconView.getDrawable();
            if (icon != null) {
                icon.setTint(ThemeUtils.getAppForegroundColor());
                iconView.setImageLevel(isSearching() ? 1 : 0);
            }
        }
    }

    private static void showSearchDialog(Context context, View searchButton) {
        SearchDialog.show(
                context,
                str("morphe_comment_search_dialog_title"),
                str("morphe_comment_search_hint"),
                isSearching() ? searchText : "",
                newText -> applyFilterAndReload(searchButton, newText),
                str("morphe_comment_search_clear"),
                () -> applyFilterAndReload(searchButton, "")
        );
    }
}
