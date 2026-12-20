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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import androidx.annotation.Nullable;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.WireFormat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.components.BufferAsciiStrings;
import app.morphe.extension.shared.patches.components.ContextInterface;
import app.morphe.extension.shared.patches.components.Filter;
import app.morphe.extension.shared.patches.components.LithoFilterPatch;
import app.morphe.extension.shared.patches.components.StringFilterGroup;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.innertube.ElementTexts.CommentData;
import app.morphe.extension.youtube.innertube.ElementTexts.Element;
import app.morphe.extension.youtube.innertube.ElementTexts.ElementModel;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.patches.comments.TimedCommentsSheet;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsSheet;
import app.morphe.extension.youtube.patches.utils.FeedVideoCardsPatch;
import app.morphe.extension.youtube.patches.utils.SearchDialog;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.EngagementPanel;
<<<<<<< HEAD
import app.morphe.extension.youtube.shared.SectionList;
=======
import app.morphe.extension.youtube.shared.ShortsPlayerState;
>>>>>>> ci-dev

/**
 * Shows only the comments that contain the searched words, and passively indexes loaded
 * comment threads via {@link Element} protobufs so users can browse the most-discussed word tags
 * without global text-span hooks or header reparenting.
 */
@SuppressWarnings("unused")
public final class CommentsSearchFilter extends Filter {

    private static final String SEARCH_BUTTON_TAG = "morphe_comment_search_button";
    private static final String TAGS_BUTTON_TAG = "morphe_comment_tags_button";
    private static final String TIMED_BUTTON_TAG = "morphe_timed_comments_button";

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

    private static final String COMMENT_THREAD_PATH = "comment_thread.e";

    private static final int MIN_ID_LENGTH = 24;
    private static final int MAX_IDS_PER_COMMENT = 40;
    private static final int MAX_IDS = 4000;

    private static final Pattern SEARCH_TERM_PATTERN = Pattern.compile("\"([^\"]*)\"|(\\S+)");

    /**
     * The last comment searched, whose replies can be laid out after it outside the comment.
     * <p>
     * Litho lays out on more than one thread, so each thread keeps its own comment.
     */
    private static final ThreadLocal<CommentDecision> lastComment = new ThreadLocal<>();
    private static final ThreadLocal<String> lastIndexedCommentPath = new ThreadLocal<>();

    /**
     * Comments of the ids found in their buffers. On some app versions the button that shows the replies
     * of a comment is not inside the comment, and it's found by the ids it shares with its comment,
     * as it can be laid out apart from its comment, such as when scrolling back to it.
     */
    private static final Map<String, CommentDecision> commentIds = Collections.synchronizedMap(
            Utils.createSizeRestrictedMap(MAX_IDS));

    /**
     * If a button that shows the replies of a comment was laid out outside the comments. Until then,
     * the ids of the comments are not needed, and they are found only for the comments already searched
     * when the first button is laid out, as finding them takes most of the time of a search of a comment.
     */
    private static volatile boolean repliesOutsideComments;

    private static final int MAX_SEARCHED_COMMENTS = 50;

    /**
     * Comments already searched, by the hash of their buffer. Litho lays out a comment again with a new buffer
     * of the same content, such as on the main thread when the layout made on another thread is not ready,
     * or when the comment is scrolled back to.
     */
    private static final Map<Integer, SearchedComment> searchedComments = Collections.synchronizedMap(
            Utils.createSizeRestrictedMap(MAX_SEARCHED_COMMENTS));

    private static final class SearchedComment {
        final byte[] buffer;
        final List<String> terms;
        final boolean hidden;
        /**
         * Found when they are first needed, see {@link #repliesOutsideComments}.
         */
        @Nullable
        volatile List<String> ids;
        /**
         * Decision of the last layout of the comment.
         */
        volatile CommentDecision decision;

        SearchedComment(byte[] buffer, List<String> terms, boolean hidden) {
            this.buffer = buffer;
            this.terms = terms;
            this.hidden = hidden;
        }
    }

    /**
     * Type of the entity of a comment, the field number of its payload in the mutation of the entity.
     * The entity has the text, the author and the date of the comment.
     */
    private static final int COMMENT_ENTITY_TYPE = 40;

    private static final int MAX_ENTITIES = 500;

    private static final class Entity {
        final int type;
        final byte[] payload;

        Entity(int type, byte[] payload) {
            this.type = type;
            this.payload = payload;
        }
    }

    /**
     * Entities sent while searching, by the start of their key that is an id (see {@link #findIds(byte[], int)}).
     * The element of a comment has no text of the comment, but the keys of the entities that have the texts.
     */
    private static final Map<String, Entity> entities = Collections.synchronizedMap(
            Utils.createSizeRestrictedMap(MAX_ENTITIES));

    private static final byte[] EMPTY_ELEMENT = new byte[0];

    /**
     * Marks an id found in comments that are shown and in comments that are hidden,
     * such as an id of the layout, which tells nothing of the comment.
     */
    private static final CommentDecision AMBIGUOUS_ID = new CommentDecision(Collections.emptyList(), false);

    private static final class CommentDecision {
        final List<String> terms;
        final boolean hidden;
        boolean hideReplies;

        CommentDecision(List<String> terms, boolean hidden) {
            this.terms = terms;
            this.hidden = hidden;
            this.hideReplies = hidden;
        }
    }

    /**
     * The button that shows the replies of a comment, which is not inside the comment on some app versions.
     */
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
            if (!repliesOutsideComments) {
                repliesOutsideComments = true;
                synchronized (searchedComments) {
                    for (SearchedComment searched : searchedComments.values()) {
                        CommentDecision decision = searched.decision;
                        if (decision != null) {
                            rememberIds(searched, decision);
                        }
                    }
                }
            }
            return isRepliesHidden(path, buffer, terms, last);
        }

        // Only the outermost component of the comment, the component right inside the thread such as
        // 'comment_thread.e|ContainerType|', holds the whole comment, such as its author and its text,
        // and it shows or hides the comment as a whole. The inner components are never hidden: Litho also
        // lays them out apart from their comment, such as the like button when its count changes or the
        // button that shows the replies, and their buffer holds only their own part of the comment.
        // As all comments are laid out from the same components, their paths do not tell which comment
        // an inner component is of, but the inner components of a hidden comment are never shown anyway.
        String commentPath = path.toString();
        final int identifierStart = commentPath.lastIndexOf('|', commentPath.length() - 2)
                - identifier.length();
        if (identifierStart < 0 || !commentPath.startsWith(identifier, identifierStart)
                || (identifierStart > 0 && commentPath.charAt(identifierStart - 1) != '|')) {
            return false;
        }

        if (buffer.length == 0) {
            return false; // Nothing to search.
        }

        final int contentHash = Arrays.hashCode(buffer);
        SearchedComment searched = searchedComments.get(contentHash);
        if (searched == null || searched.terms != terms || !Arrays.equals(searched.buffer, buffer)) {
            // The buffer is not text, but the text of the comment is in it as UTF-8.
            String text = foldCase(new String(buffer, StandardCharsets.UTF_8));
            searched = new SearchedComment(buffer, terms, !containsAllTerms(text, terms));
            searchedComments.put(contentHash, searched);
        }
        final boolean hidden = searched.hidden;
        CommentDecision decision = new CommentDecision(terms, hidden);
        lastComment.set(decision);
        searched.decision = decision;
        if (repliesOutsideComments) {
            rememberIds(searched, decision);
        }
        if (hidden) {
            // The comment is not the root of its element, so its list item would stay in the list with
            // no height, and scrolling would lay out and bind many empty items for each comment shown.
            // The list is loaded again when the search changes, which brings the removed comments back.
            LithoFilterPatch.removeFilteredElementListItem(contextInterface);
        }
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
        for (String id : findIds(buffer, MAX_IDS_PER_COMMENT)) {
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

    private static void rememberIds(SearchedComment searched, CommentDecision decision) {
        List<String> ids = searched.ids;
        if (ids == null) {
            ids = findIds(searched.buffer, MAX_IDS_PER_COMMENT);
            searched.ids = ids;
        }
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

    /**
     * @return Texts of the buffer that look like ids, such as the id of the comment.
     */
    private static List<String> findIds(byte[] buffer, int maxIds) {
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
                    if (ids.size() >= maxIds) break;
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
        searchedComments.clear();
        entities.clear();
        Logger.printDebug(() -> "Comments search: " + terms);
    }

    /**
     * Injection point.
     * Called for each entity sent by the server, before the elements that refer to it.
     *
     * @param entityType Field number of the payload in its mutation, the type of the entity.
     */
    public static byte[] onEntityLoaded(int entityType, byte[] payload) {
        if (searchTerms.isEmpty()) {
            return payload;
        }

        try {
            if (isSearchForCurrentVideo()) {
                CodedInputStream input = CodedInputStream.newInstance(payload);
                // The key of the entity is the first field of its payload.
                final int tag = input.readTag();
                if (WireFormat.getTagFieldNumber(tag) == 1
                        && WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_LENGTH_DELIMITED) {
                    List<String> keyIds = findIds(input.readByteArray(), 1);
                    if (!keyIds.isEmpty()) {
                        entities.put(keyIds.get(0), new Entity(entityType, payload));
                    }
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "onEntityLoaded failure", ex);
        }

        return payload;
    }

    /**
     * Injection point.
     * Called on the main thread for each element that is loaded, before it's laid out.
     * <p>
     * The filter hides a comment only when Litho lays it out. While searching, most comments of each page are hidden,
     * so a page fills little of the list and all its comments are laid out at once on the main thread, which makes
     * scrolling lag. A comment that does not contain the searched words is removed here instead, before it's laid out.
     * The comment is searched in its element and in the entities its element refers to, which the server sends before
     * the elements. Those have every text of the comment that the filter searches, except the names of the templates
     * that lay out the comment and the labels of its buttons, which are not words of the comment.
     */
    public static byte[] onElementLoaded(byte[] bytes) {
        List<String> terms = searchTerms;
        if (terms.isEmpty()) {
            return bytes;
        }

        try {
            // The identifier of the element is the first template in the element,
            // as other elements can have a comment thread inside them.
            String elementText = FeedVideoCardsPatch.getElementText(bytes);
            final int templateEnd = FeedVideoCardsPatch.indexOfTemplateExtension(elementText, 0) + ".e".length();
            if (!elementText.startsWith(COMMENT_THREAD_PATH, templateEnd - COMMENT_THREAD_PATH.length())
                    || !isSearchForCurrentVideo()) {
                return bytes;
            }

            byte[] commentEntity = null;
            StringBuilder text = new StringBuilder(new String(bytes, StandardCharsets.UTF_8));
            for (String id : new LinkedHashSet<>(findIds(bytes, Integer.MAX_VALUE))) {
                Entity entity = entities.get(id);
                if (entity != null) {
                    if (entity.type == COMMENT_ENTITY_TYPE) {
                        commentEntity = entity.payload;
                    }
                    text.append('\n').append(new String(entity.payload, StandardCharsets.UTF_8));
                }
            }
            if (commentEntity == null || containsAllTerms(foldCase(text.toString()), terms)) {
                return bytes; // The filter searches the comment when it's laid out.
            }

            // The replies of the comment can be laid out outside the comment on some app versions,
            // and are hidden by the ids they share with the comment.
            SearchedComment searched = new SearchedComment(commentEntity, terms, true);
            CommentDecision decision = new CommentDecision(terms, true);
            searched.decision = decision;
            searchedComments.put(Arrays.hashCode(commentEntity), searched);
            if (repliesOutsideComments) {
                rememberIds(searched, decision);
            }
            Logger.printDebug(() -> "Removing comment before it's laid out");
            return EMPTY_ELEMENT;
        } catch (Exception ex) {
            Logger.printException(() -> "onElementLoaded failure", ex);
        }

        return bytes;
    }

    /**
     * Injection point.
<<<<<<< HEAD
=======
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
>>>>>>> ci-dev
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
        View anchorForTimed = header.findViewWithTag(TAGS_BUTTON_TAG);
        if (anchorForTimed == null || anchorForTimed.getVisibility() != View.VISIBLE) {
            anchorForTimed = searchButton;
        }
        updateTimedButton(header, anchorForTimed, isCommentsPanel);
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
        button.setContentDescription(str("morphe_comment_search_title"));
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

    private static void updateTimedButton(ViewGroup header, View anchorButton, boolean isCommentsPanel) {
        View timedButton = header.findViewWithTag(TIMED_BUTTON_TAG);
        if (!Settings.TIMED_COMMENTS_SHEET.get()) {
            if (timedButton != null) {
                timedButton.setVisibility(View.GONE);
            }
            return;
        }

        if (timedButton == null) {
            timedButton = createTimedButton(header, anchorButton);
            if (timedButton == null) {
                return;
            }
        } else if (header instanceof RelativeLayout
                && timedButton.getLayoutParams() instanceof RelativeLayout.LayoutParams rlp) {
            if (anchorButton.getId() == View.NO_ID) {
                anchorButton.setId(View.generateViewId());
            }
            rlp.addRule(RelativeLayout.START_OF, anchorButton.getId());
        }

        timedButton.setVisibility(isCommentsPanel ? View.VISIBLE : View.GONE);
        if (isCommentsPanel && timedButton instanceof ViewGroup group
                && group.getChildAt(0) instanceof ImageView iconView
                && iconView.getDrawable() != null) {
            iconView.getDrawable().setTint(ThemeUtils.getAppForegroundColor());
        }
    }

    @Nullable
    private static View createTimedButton(ViewGroup header, View anchorButton) {
        Context context = header.getContext();
        Drawable icon = ResourceUtils.getDrawable("morphe_timed_comments_button");
        if (icon == null) {
            Logger.printDebug(() -> "Timed comments drawable not found");
            return null;
        }

        ViewGroup.LayoutParams params;
        if (header instanceof LinearLayout) {
            LinearLayout.LayoutParams linearParams = new LinearLayout.LayoutParams(Dim.dp48, Dim.dp48);
            linearParams.gravity = Gravity.CENTER_VERTICAL;
            params = linearParams;
        } else if (header instanceof RelativeLayout) {
            if (anchorButton.getId() == View.NO_ID) {
                anchorButton.setId(View.generateViewId());
            }
            RelativeLayout.LayoutParams relativeParams = new RelativeLayout.LayoutParams(Dim.dp48, Dim.dp48);
            relativeParams.addRule(RelativeLayout.START_OF, anchorButton.getId());
            relativeParams.addRule(RelativeLayout.CENTER_VERTICAL);
            params = relativeParams;
        } else {
            return null;
        }

        FrameLayout button = new FrameLayout(context);
        button.setTag(TIMED_BUTTON_TAG);
        button.setId(View.generateViewId());
        button.setContentDescription(str("morphe_timed_comments_title"));
        button.setClickable(true);
        button.setFocusable(true);

        ImageView iconView = new ImageView(context);
        iconView.setImageDrawable(icon.mutate());
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.addView(iconView, new FrameLayout.LayoutParams(Dim.dp24, Dim.dp24, Gravity.CENTER));
        button.setOnClickListener(view -> TimedCommentsSheet.show(view.getContext(), VideoInformation.getVideoId()));

        header.addView(button, Math.max(header.indexOfChild(anchorButton), 0), params);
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
                str("morphe_comment_search_title"),
                str("morphe_comment_search_hint"),
                isSearching() ? searchText : "",
<<<<<<< HEAD
                newText -> {
                    setSearch(newText);
                    updateSearchButtonIcon(searchButton);
                    if (!SectionList.reloadClosest(searchButton)) {
                        // Such as only quotes, which are not a search.
                        Utils.showSnackbarLong(str(!isSearching()
                                ? "morphe_comment_search_cleared"
                                : "morphe_comment_search_applied"));
                    }
                },
                str("morphe_settings_clear"),
                () -> {
                    setSearch("");
                    updateSearchButtonIcon(searchButton);
                    if (!SectionList.reloadClosest(searchButton)) {
                        Utils.showSnackbarLong(str("morphe_comment_search_cleared"));
                    }
                }
=======
                newText -> applyFilterAndReload(searchButton, newText),
                str("morphe_settings_clear"),
                () -> applyFilterAndReload(searchButton, "")
>>>>>>> ci-dev
        );
    }
}
