/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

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
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Adds the Playlist &amp; Watch Later Tags / Channel Categories action bar item alongside
 * YouTube's Playlist search action without touching any view-tree listeners.
 */
public final class PlaylistTagsMenu {

    private static final String PLAYLIST_BROWSE_ID_PREFIX = "VL";
    private static final int MENU_ITEM_ID = View.generateViewId();

    private static WeakReference<MenuItem> tagsMenuItemRef = new WeakReference<>(null);
    private static volatile String currentBrowseId = "";

    private PlaylistTagsMenu() {
    }

    public static void setBrowseId(@Nullable String browseId) {
        currentBrowseId = browseId == null ? "" : browseId;
        updateVisibility();
    }

    public static void addTagsMenuItem(Menu menu, MenuItem searchItem, String browseId) {
        try {
            currentBrowseId = browseId == null ? "" : browseId;
            if (!Settings.PLAYLIST_TAGS.get()) {
                return;
            }
            if (menu.findItem(MENU_ITEM_ID) != null) {
                updateVisibility();
                return;
            }
            Drawable icon = ResourceUtils.getDrawable("morphe_playlist_tags_button");
            if (icon == null) {
                Logger.printException(() -> "morphe_playlist_tags_button drawable not found");
                return;
            }
            icon.mutate().setTint(ThemeUtils.getAppForegroundColor());

            int order = Math.max(0, searchItem.getOrder() - 2);
            MenuItem tagsItem = menu.add(Menu.NONE, MENU_ITEM_ID, order,
                    str("morphe_playlist_tags_menu_title"));
            tagsItem.setIcon(icon);
            tagsItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
            tagsItem.setOnMenuItemClickListener(item -> {
                openTagsExplorer();
                return true;
            });
            tagsMenuItemRef = new WeakReference<>(tagsItem);
            updateVisibility();
        } catch (Exception ex) {
            Logger.printException(() -> "addTagsMenuItem failure", ex);
        }
    }

    public static void updateVisibility() {
        MenuItem item = tagsMenuItemRef.get();
        if (item != null) {
            item.setVisible(Settings.PLAYLIST_TAGS.get() && isPlaylistBrowseId(currentBrowseId));
        }
    }

    public static void openTagsExplorer() {
        String browseId = currentBrowseId;
        Activity activity = Utils.getActivity();
        if (!isPlaylistBrowseId(browseId) || activity == null) {
            return;
        }
        String playlistId = browseId.substring(PLAYLIST_BROWSE_ID_PREFIX.length());
        PlaylistTagsExplorerSheet.show(activity, playlistId);
    }

    private static boolean isPlaylistBrowseId(String browseId) {
        return browseId != null
                && browseId.length() > PLAYLIST_BROWSE_ID_PREFIX.length()
                && browseId.startsWith(PLAYLIST_BROWSE_ID_PREFIX);
    }
}
