/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.youtube.patches.utils.requests.PlaylistCatalogRequest;
import app.morphe.extension.youtube.patches.utils.requests.PlaylistCatalogRequest.CatalogItem;

/**
 * Coordinates progressive InnerTube syncing (up to 5,000+ playlist / Watch Later videos)
 * into {@link PlaylistTagsDatabase}, skipping redundant network requests when a fresh SQLite snapshot exists.
 */
public final class PlaylistTagsSyncService {

    /** 15-minute freshness window before re-syncing automatically unless forced by the user. */
    private static final long AUTO_SYNC_STALE_MS = 15 * 60 * 1000L;

    public interface SyncListener {
        void onSnapshotUpdated(PlaylistTagsDatabase.Snapshot snapshot, int pagesFetched, boolean isComplete);

        void onSyncError(@Nullable Exception ex);
    }

    private static final Map<String, AtomicBoolean> ACTIVE_SYNCS = new ConcurrentHashMap<>();

    private PlaylistTagsSyncService() {
    }

    public static boolean isStale(PlaylistTagsDatabase.Snapshot snapshot) {
        if (snapshot.meta.lastSyncedMs <= 0L || snapshot.allVideos.isEmpty()) {
            return true;
        }
        return (System.currentTimeMillis() - snapshot.meta.lastSyncedMs) > AUTO_SYNC_STALE_MS;
    }

    public static Runnable startSync(@NonNull Context context,
                                     @NonNull String playlistId,
                                     @NonNull SyncListener listener) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final Context appContext = context.getApplicationContext();

        AtomicBoolean lock = ACTIVE_SYNCS.computeIfAbsent(playlistId, k -> new AtomicBoolean(false));
        if (!lock.compareAndSet(false, true)) {
            // Another sync is already running for this playlist; return no-op handle.
            return () -> cancelled.set(true);
        }

        Utils.runOnBackgroundThread(() -> {
            long syncToken = System.currentTimeMillis();
            int[] totalSynced = {0};
            boolean[] finished = {false};

            try {
                Map<String, String> headers = AuthUtils.getRequestHeader();
                PlaylistTagsDatabase db = PlaylistTagsDatabase.getInstance(appContext);

                PlaylistCatalogRequest.fetchAllPages(
                        playlistId,
                        headers,
                        cancelled::get,
                        new PlaylistCatalogRequest.PageListener() {
                            @Override
                            public void onPage(String playlistTitle,
                                               List<CatalogItem> pageItems,
                                               int pageNumber,
                                               boolean isComplete) {
                                if (cancelled.get()) return;

                                if (!pageItems.isEmpty()) {
                                    db.upsertPage(playlistId, playlistTitle, pageItems, syncToken);
                                    totalSynced[0] += pageItems.size();
                                }
                                if (isComplete) {
                                    db.finishSync(playlistId, playlistTitle, syncToken, totalSynced[0]);
                                    finished[0] = true;
                                }

                                // Refresh UI on page 1, every 3rd page (~300 items), and at completion
                                // so 5,000-item syncs feel responsive without re-querying SQLite on every page.
                                if (isComplete || pageNumber == 1 || (pageNumber % 3 == 0)) {
                                    PlaylistTagsDatabase.Snapshot snap = db.loadSnapshot(playlistId);
                                    Utils.runOnMainThread(() -> {
                                        if (!cancelled.get()) {
                                            listener.onSnapshotUpdated(snap, pageNumber, isComplete);
                                        }
                                    });
                                }
                            }

                            @Override
                            public void onError(@Nullable Exception ex) {
                                if (cancelled.get()) return;
                                Utils.runOnMainThread(() -> {
                                    if (!cancelled.get()) {
                                        listener.onSyncError(ex);
                                    }
                                });
                            }
                        }
                );
            } catch (Exception ex) {
                Logger.printException(() -> "startSync failure for playlist: " + playlistId, ex);
                if (!cancelled.get()) {
                    Utils.runOnMainThread(() -> listener.onSyncError(ex));
                }
            } finally {
                lock.set(false);
                if (!finished[0] && !cancelled.get() && totalSynced[0] > 0) {
                    // Partial fetch succeeded before termination: emit latest snapshot without pruning existing tail.
                    PlaylistTagsDatabase.Snapshot snap = PlaylistTagsDatabase.getInstance(appContext).loadSnapshot(playlistId);
                    Utils.runOnMainThread(() -> listener.onSnapshotUpdated(snap, -1, true));
                }
            }
        });

        return () -> cancelled.set(true);
    }
}
