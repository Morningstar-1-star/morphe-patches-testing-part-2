/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.components;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import android.os.SystemClock;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.components.BufferAsciiStrings;
import app.morphe.extension.shared.patches.components.BufferPhraseFilter;
import app.morphe.extension.shared.patches.components.ContextInterface;
import app.morphe.extension.shared.patches.components.Filter;
import app.morphe.extension.shared.patches.components.StringFilterGroup;
import app.morphe.extension.youtube.patches.PlaylistOptimisticRemover;
import app.morphe.extension.youtube.patches.PlaylistPatch;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.patches.playback.VideoProgressStore;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.NavigationBar;
import app.morphe.extension.youtube.shared.PlayerType;

/**
 * Lightweight Litho filter handling:
 * 1) Instant optimistic tombstone hiding for rapidly left-swiped playlist items.
 * 2) Hiding >=80%/90%/100% watched videos on the Homepage feed.
 * 3) Deduplicating repeatedly recommended videos on Home and Related feeds (Phase 4).
 */
@SuppressWarnings("unused")
public final class WatchedAndDedupFilter extends Filter {

    private static final int MAX_DEDUP_ENTRIES = 160;

    private final StringFilterGroup feedCardGroup = new StringFilterGroup(
            null,
            "home_video_with_context.e",
            "video_with_context.e",
            "related_video_with_context.e",
            "video_lockup_with_attachment.e",
            "compact_video.e",
            "lockup.e"
    );

    private final StringFilterGroup playlistItemGroup = new StringFilterGroup(
            null,
            "playlist_video",
            "playlist_entry",
            "playlist_video_item"
    );

    private static final long HOME_DEDUP_WINDOW_MS = 120_000L;
    private static volatile long lastHomeResetMs;
    @Nullable
    private static volatile NavigationBar.NavigationButton lastNavButton;

    private static final Map<String, String> HOME_SEEN_PATHS =
            Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_DEDUP_ENTRIES;
                }
            });

    private static volatile String lastRelatedWatchId = "";
    private static final Map<String, String> RELATED_SEEN_PATHS =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 80;
                }
            });

    public WatchedAndDedupFilter() {
        addPathCallbacks(feedCardGroup, playlistItemGroup);
    }

    public static void clearSessionState() {
        HOME_SEEN_PATHS.clear();
        RELATED_SEEN_PATHS.clear();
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
        // Only inspect the exact root of a feed item (identifier|hash|CellType|).
        // Checking descendant sub-components causes a card to collide with its own children
        // and blank out the entire Home feed.
        if (matchedGroup == feedCardGroup && (contentIndex != 0 || !Utils.endsWith(path, "|CellType|"))) {
            return false;
        }
        if (matchedGroup == playlistItemGroup && !Utils.endsWith(path, "|CellType|")) {
            return false;
        }
        String pStr = path.toString();

        final boolean checkTombstone = PlaylistOptimisticRemover.hasActiveTombstones();
        final boolean checkHomeWatched = Settings.WATCHED_HIDE_HOME_FEED.get();
        final boolean checkDedup = Settings.DEDUP_RECOMMENDATIONS.get();
        if (!checkTombstone && !checkHomeWatched && !checkDedup) {
            return false;
        }

        String videoId = BufferPhraseFilter.extractVideoIdFromBuffer(buffer);
        if (videoId == null || videoId.isEmpty()) {
            return false;
        }

        // 1. Keep fast left-swiped or batch-deleted playlist items hidden seamlessly.
        if (checkTombstone && PlaylistPatch.isPlaylistShown()) {
            String activePlaylist = PlaylistPatch.getActivePlaylistId();
            if (PlaylistOptimisticRemover.isOptimisticallyRemoved(activePlaylist, videoId)) {
                return true;
            }
        }

        // Never filter videos when user explicitly searches or browses playlists/library/history.
        if (PlaylistPatch.isPlaylistShown() || NavigationBar.isSearchBarActive()) {
            return false;
        }

        boolean inPlayer = PlayerType.getCurrent().isMaximizedOrFullscreen();
        NavigationBar.NavigationButton navBtn = NavigationBar.NavigationButton.getSelectedNavigationButton(contextInterface);
        if (!inPlayer && navBtn != null && navBtn != NavigationBar.NavigationButton.HOME && lastNavButton != navBtn) {
            HOME_SEEN_PATHS.clear();
            lastNavButton = navBtn;
        }
        boolean isHome = !inPlayer && (navBtn == null || navBtn == NavigationBar.NavigationButton.HOME);

        // 2. Hide Homepage videos already watched beyond the configured threshold (80/90/100%).
        if (checkHomeWatched && isHome && VideoProgressStore.shouldHideWatchedOnHome(videoId)) {
            Logger.printDebug(() -> "Hiding watched home feed video: " + videoId);
            return true;
        }

        // 3. Deduplicate repeated recommendations on Home & Related feeds while preserving first slot.
        if (checkDedup) {
            if (inPlayer && VideoProgressStore.hasReachedThreshold(
                    VideoProgressStore.getMaxPercentWatched(videoId), 90)) {
                // Skip recommending already-completed videos under the player.
                if (!videoId.equals(VideoInformation.getVideoId())) {
                    return true;
                }
            }
            if (inPlayer) {
                String currentWatch = VideoInformation.getVideoId();
                if (!currentWatch.equals(lastRelatedWatchId)) {
                    lastRelatedWatchId = currentWatch;
                    RELATED_SEEN_PATHS.clear();
                }
                return isDuplicateOccurrence(RELATED_SEEN_PATHS, videoId, pStr);
            } else if (isHome) {
                long now = SystemClock.elapsedRealtime();
                if (lastNavButton != navBtn || (now - lastHomeResetMs) > HOME_DEDUP_WINDOW_MS) {
                    HOME_SEEN_PATHS.clear();
                    lastHomeResetMs = now;
                }
                lastNavButton = navBtn;
                return isDuplicateOccurrence(HOME_SEEN_PATHS, videoId, pStr);
            }
        }

        return false;
    }

    /**
     * Records the first Litho component path for {@code videoId}.
     * Re-binds at that exact same component path always render normally;
     * duplicate cards elsewhere on the feed are suppressed.
     */
    static boolean isDuplicateOccurrence(Map<String, String> cache, String videoId, String path) {
        synchronized (cache) {
            String existingPath = cache.get(videoId);
            if (existingPath == null) {
                cache.put(videoId, path);
                return false;
            }
            return !existingPath.equals(path);
        }
    }
}
