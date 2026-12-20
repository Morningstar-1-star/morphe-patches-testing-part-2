/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/5200
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.youtube.patches.notifications.CommentRepliesSheet;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsMenu;
import app.morphe.extension.youtube.patches.utils.SearchDialog;
import app.morphe.extension.youtube.patches.utils.SearchResultsSheet;
import app.morphe.extension.youtube.patches.utils.requests.PlaylistSearchRequest;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.NavigationBar;
import app.morphe.extension.youtube.shared.NavigationBar.NavigationButton;

/**
 * Adds a search button to the action bar of a playlist page, which searches only that playlist.
 * The results are shown in the same list as {@link ChannelSearchPatch}.
 */
@SuppressWarnings("unused")
public final class PlaylistSearchPatch {

    /**
     * Playlist pages use the playlist id with this prefix as their browse id.
     */
    private static final String PLAYLIST_BROWSE_ID_PREFIX = "VL";

    private static final int MENU_SEARCH_ID = ResourceUtils.getIdIdentifier("menu_search");

    private static final int MENU_ITEM_ID = View.generateViewId();
    private static final int COMMENT_REPLIES_MENU_ITEM_ID = View.generateViewId();

    /**
     * Browse id of the page the user is on.
     */
    private static String currentBrowseId = "";

    /**
     * Playlist search item of the action bar menu that was created last.
     */
    private static WeakReference<MenuItem> menuItemRef = new WeakReference<>(null);
    private static WeakReference<MenuItem> commentRepliesMenuItemRef = new WeakReference<>(null);
    private static volatile boolean navListenerRegistered;

    /**
     * Injection point.
     * Called on main thread.
     */
    public static void setBrowseId(@Nullable String browseId) {
        try {
            currentBrowseId = browseId == null ? "" : browseId;
            if (Settings.PLAYLIST_SEARCH.get() || Settings.PLAYLIST_TAGS.get()) {
                PlaylistTagsMenu.setBrowseId(currentBrowseId);
                updateMenuItem();
            }
            updateCommentRepliesMenuItem();
        } catch (Exception ex) {
            Logger.printException(() -> "setBrowseId failure", ex);
        }
    }

    /**
     * Injection point.
     * The search feed is not a browse page, and returning to it from a playlist sets no browse id.
     */
    public static void clearBrowseId() {
        setBrowseId(null);
    }

    /**
     * Injection point.
     * Called after the menu of the action bar of a page is created. Only pages with a search item get
     * the playlist search item, and it is shown only while a playlist is open.
     */
    public static void addSearchMenuItem(Menu menu) {
        try {
            MenuItem searchItem = menu.findItem(MENU_SEARCH_ID);

            if (Settings.COMMENT_REPLIES_INBOX.get()) {
                addCommentRepliesMenuItem(menu, searchItem);
            }

            if (!Settings.PLAYLIST_SEARCH.get() && !Settings.PLAYLIST_TAGS.get()) {
                return;
            }

            if (searchItem == null) {
                return;
            }

            if (Settings.PLAYLIST_TAGS.get()) {
                PlaylistTagsMenu.addTagsMenuItem(menu, searchItem, currentBrowseId);
            }

            if (!Settings.PLAYLIST_SEARCH.get() || menu.findItem(MENU_ITEM_ID) != null) {
                return;
            }

            Drawable icon = ResourceUtils.getDrawable("morphe_playlist_search_button");
            if (icon == null) {
                Logger.printException(() -> "addSearchMenuItem drawable not found");
                return;
            }
            icon.mutate().setTint(ThemeUtils.getAppForegroundColor());

            // Placed before the search item of YouTube.
            MenuItem menuItem = menu.add(Menu.NONE, MENU_ITEM_ID, searchItem.getOrder() - 1,
                    str("morphe_playlist_search_hint"));
            menuItem.setIcon(icon);
            menuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
            menuItem.setOnMenuItemClickListener(item -> {
                showSearchDialog();
                return true;
            });
            menuItemRef = new WeakReference<>(menuItem);
            updateMenuItem();
        } catch (Exception ex) {
            Logger.printException(() -> "addSearchMenuItem failure", ex);
        }
    }

    private static void addCommentRepliesMenuItem(Menu menu, @Nullable MenuItem searchItem) {
        try {
            if (!navListenerRegistered) {
                navListenerRegistered = true;
                NavigationBar.addOnNavigationButtonChangedListener(btn ->
                        Utils.runOnMainThreadNowOrLater(PlaylistSearchPatch::updateCommentRepliesMenuItem));
            }
            if (menu.findItem(COMMENT_REPLIES_MENU_ITEM_ID) != null) {
                updateCommentRepliesMenuItem();
                return;
            }
            Drawable icon = ResourceUtils.getDrawable("morphe_comment_search_button");
            if (icon == null) {
                icon = ResourceUtils.getDrawable("morphe_comment_tags_button");
            }
            if (icon == null) {
                return;
            }
            icon.mutate().setTint(ThemeUtils.getAppForegroundColor());

            int order = searchItem != null ? Math.max(0, searchItem.getOrder() - 3) : 0;
            MenuItem repliesItem = menu.add(Menu.NONE, COMMENT_REPLIES_MENU_ITEM_ID, order,
                    str("morphe_comment_replies_menu_title"));
            repliesItem.setIcon(icon);
            repliesItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
            repliesItem.setOnMenuItemClickListener(item -> {
                CommentRepliesSheet.show(Utils.getActivity());
                return true;
            });
            commentRepliesMenuItemRef = new WeakReference<>(repliesItem);
            updateCommentRepliesMenuItem();
        } catch (Exception ex) {
            Logger.printException(() -> "addCommentRepliesMenuItem failure", ex);
        }
    }

    private static void updateCommentRepliesMenuItem() {
        MenuItem item = commentRepliesMenuItemRef.get();
        if (item != null) {
            final boolean isNotifications = currentBrowseId.startsWith("FEnotifications")
                    || NavigationButton.getSelectedNavigationButton() == NavigationButton.NOTIFICATIONS;
            item.setVisible(Settings.COMMENT_REPLIES_INBOX.get() && isNotifications);
        }
    }

    private static void updateMenuItem() {
        MenuItem menuItem = menuItemRef.get();
        if (menuItem != null) {
            menuItem.setVisible(isPlaylistBrowseId(currentBrowseId));
        }
    }

    private static void showSearchDialog() {
        String browseId = currentBrowseId;
        Activity activity = Utils.getActivity();
        if (!isPlaylistBrowseId(browseId) || activity == null) {
            return;
        }
        String playlistId = browseId.substring(PLAYLIST_BROWSE_ID_PREFIX.length());

        SearchDialog.show(activity, str("morphe_playlist_search_hint"),
                query -> search(activity, playlistId, query));
    }

    private static void search(Activity activity, String playlistId, String query) {
        Logger.printDebug(() -> "Searching playlist: " + playlistId + " for: " + query);

        SearchController controller = new SearchController(activity, playlistId, query);
        PlaylistSearchRequest.fetch(playlistId, query, AuthUtils.getRequestHeader(),
                controller::isCancelled, controller);
    }

    private static final class SearchController implements PlaylistSearchRequest.Callback {
        private final String playlistId;
        private final SearchResultsSheet sheet;
        private volatile boolean isCancelled;

        private SearchController(Activity activity, String playlistId, String query) {
            this.playlistId = playlistId;
            sheet = new SearchResultsSheet(activity, query, str("morphe_playlist_search_results"),
                    null, this::cancel);
        }

        private boolean isCancelled() {
            return isCancelled || !sheet.isShowing();
        }

        private void cancel() {
            isCancelled = true;
        }

        @Override
        public void onResults(@Nullable PlaylistSearchRequest.Results results, boolean isComplete) {
            Utils.runOnMainThreadNowOrLater(() -> {
                if (isCancelled()) {
                    return;
                }
                if (results == null) {
                    sheet.showState(str("morphe_playlist_search_failed"));
                    return;
                }
                sheet.setScopeName(results.playlistTitle);
                if (results.matches.isEmpty()) {
                    if (isComplete) {
                        sheet.showState(str("morphe_playlist_search_no_results"));
                    }
                    return;
                }
                // The rest of the playlist can still be searched.
                sheet.showVideos(results.matches, playlistId, !isComplete);
            });
        }
    }

    private static boolean isPlaylistBrowseId(String browseId) {
        return browseId.length() > PLAYLIST_BROWSE_ID_PREFIX.length()
                && browseId.startsWith(PLAYLIST_BROWSE_ID_PREFIX);
    }
}
