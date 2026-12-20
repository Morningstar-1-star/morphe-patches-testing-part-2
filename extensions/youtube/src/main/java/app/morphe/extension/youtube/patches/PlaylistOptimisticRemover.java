/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase;
import app.morphe.extension.youtube.patches.utils.requests.EditPlaylistRequest;
import app.morphe.extension.youtube.patches.utils.requests.GetPlaylistItemsRequest;

/**
 * Keeps left-swipe playlist deletions instant and bounce-free even when swiping rapidly:
 * 1) Records optimistic tombstones immediately so recycled Litho rows stay hidden at swipe speed.
 * 2) Coalesces rapid consecutive deletions into background batches of 50 via EditPlaylistRequest.batchRemove.
 */
public final class PlaylistOptimisticRemover {

    private static final long TOMBSTONE_TTL_MS = 180_000L;
    private static final long BATCH_FLUSH_DELAY_MS = 180L;

    private static final Map<String, Long> REMOVED_TOMBSTONES = new ConcurrentHashMap<>();
    private static final Map<String, Set<String>> PENDING_BY_PLAYLIST = new LinkedHashMap<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static final Runnable FLUSH_RUNNABLE = PlaylistOptimisticRemover::flushPendingBatches;

    private PlaylistOptimisticRemover() {
    }

    private static String key(@Nullable String playlistId, String videoId) {
        String pid = (playlistId == null || playlistId.isEmpty()) ? "*" : playlistId;
        return pid + "|" + videoId;
    }

    public static void markRemovedSilently(@Nullable String playlistId, String videoId) {
        if (videoId == null || videoId.isEmpty()) return;
        long expiry = SystemClock.elapsedRealtime() + TOMBSTONE_TTL_MS;
        if (playlistId != null && !playlistId.isEmpty()) {
            REMOVED_TOMBSTONES.put(key(playlistId, videoId), expiry);
        } else {
            REMOVED_TOMBSTONES.put(key("*", videoId), expiry);
        }
    }

    public static void recordSwipeRemoved(@Nullable String playlistId, @Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) return;
        markRemovedSilently(playlistId, videoId);
        if (playlistId == null || playlistId.isEmpty()) {
            return;
        }
        synchronized (PENDING_BY_PLAYLIST) {
            PENDING_BY_PLAYLIST.computeIfAbsent(playlistId, k -> new LinkedHashSet<>()).add(videoId);
        }
        MAIN_HANDLER.removeCallbacks(FLUSH_RUNNABLE);
        MAIN_HANDLER.postDelayed(FLUSH_RUNNABLE, BATCH_FLUSH_DELAY_MS);
    }

    public static boolean isOptimisticallyRemoved(@Nullable String activePlaylistId, @Nullable String videoId) {
        if (videoId == null || videoId.isEmpty() || REMOVED_TOMBSTONES.isEmpty()) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        Long t1 = activePlaylistId == null ? null : REMOVED_TOMBSTONES.get(key(activePlaylistId, videoId));
        if (t1 != null) {
            if (now <= t1) return true;
            REMOVED_TOMBSTONES.remove(key(activePlaylistId, videoId));
        }
        Long tAny = REMOVED_TOMBSTONES.get(key("*", videoId));
        if (tAny != null) {
            if (now <= tAny) return true;
            REMOVED_TOMBSTONES.remove(key("*", videoId));
        }
        return false;
    }

    public static boolean hasActiveTombstones() {
        return !REMOVED_TOMBSTONES.isEmpty();
    }

    private static void flushPendingBatches() {
        final Map<String, List<String>> snapshot;
        synchronized (PENDING_BY_PLAYLIST) {
            if (PENDING_BY_PLAYLIST.isEmpty()) return;
            snapshot = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> e : PENDING_BY_PLAYLIST.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    snapshot.put(e.getKey(), new ArrayList<>(e.getValue()));
                }
            }
            PENDING_BY_PLAYLIST.clear();
        }

        if (AuthUtils.isNotLoggedIn()) {
            return;
        }
        final Map<String, String> headers = AuthUtils.getRequestHeader();
        Utils.runOnBackgroundThread(() -> {
            Context ctx = Utils.getContext();
            for (Map.Entry<String, List<String>> entry : snapshot.entrySet()) {
                String playlistId = entry.getKey();
                List<String> videoIds = entry.getValue();
                try {
                    Map<String, String> idToSetId = GetPlaylistItemsRequest.fetchVideoIds(playlistId, headers);
                    List<String> setIds = new ArrayList<>();
                    List<String> fallbackIds = new ArrayList<>();
                    for (String vid : videoIds) {
                        String sid = idToSetId == null ? null : idToSetId.get(vid);
                        if (sid != null && !sid.isEmpty()) {
                            setIds.add(sid);
                        } else {
                            fallbackIds.add(vid);
                        }
                    }
                    for (int i = 0; i < setIds.size(); i += 50) {
                        EditPlaylistRequest.batchRemove(
                                playlistId, setIds.subList(i, Math.min(i + 50, setIds.size())), null, headers);
                    }
                    for (int i = 0; i < fallbackIds.size(); i += 50) {
                        EditPlaylistRequest.batchRemove(
                                playlistId, null, fallbackIds.subList(i, Math.min(i + 50, fallbackIds.size())), headers);
                    }
                    if (ctx != null) {
                        PlaylistTagsDatabase.getInstance(ctx).deleteVideosFromCache(playlistId, videoIds);
                    }
                } catch (Exception ex) {
                    Logger.printException(() -> "flushPendingBatches failed for " + playlistId, ex);
                }
            }
        });
    }
}
