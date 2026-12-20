/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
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
 * per account &amp; playlist scope with persistent checkpoints so reopening the app resumes
 * cleanly from the last saved continuation rather than restarting at 0.
 */
public final class PlaylistTagsSyncService {

    /** 15-minute freshness window before checking incremental updates unless forced. */
    private static final long AUTO_SYNC_STALE_MS = 15 * 60 * 1000L;
    private static final long CHECKPOINT_RESUME_MAX_AGE_MS = 24 * 60 * 60 * 1000L;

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
        return startSync(context, playlistId, false, listener);
    }

    public static Runnable startSync(@NonNull Context context,
                                     @NonNull String playlistId,
                                     boolean forceFullResync,
                                     @NonNull SyncListener listener) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final Context appContext = context.getApplicationContext();
        final String scopedSyncKey = PlaylistTagsDatabase.scopeKeyFor(playlistId);

        AtomicBoolean lock = ACTIVE_SYNCS.computeIfAbsent(scopedSyncKey, k -> new AtomicBoolean(false));
        if (!lock.compareAndSet(false, true)) {
            return () -> cancelled.set(true);
        }

        Utils.runOnBackgroundThread(() -> {
            final PlaylistTagsDatabase db = PlaylistTagsDatabase.getInstance(appContext);
            PlaylistTagsDatabase.SyncCheckpoint cp = forceFullResync ? null : db.loadCheckpoint(playlistId);
            if (forceFullResync) {
                db.clearCheckpoint(playlistId);
            }

            final boolean resumingMidSync = cp != null && cp.inProgress
                    && !cp.continuationToken.isEmpty()
                    && cp.activeSyncToken > 0L
                    && (System.currentTimeMillis() - cp.updatedMs) < CHECKPOINT_RESUME_MAX_AGE_MS;

            final long syncToken = resumingMidSync ? cp.activeSyncToken : System.currentTimeMillis();
            final String resumeToken = resumingMidSync ? cp.continuationToken : null;
            final int startPosition = resumingMidSync ? cp.nextPosition : 0;
            final String[] headVideoHolder = {resumingMidSync ? cp.headVideoId : ""};

            // When not resuming mid-sync, check whether a completed head checkpoint lets us merge only new top items.
            PlaylistTagsDatabase.Snapshot existingSnap = (!forceFullResync && !resumingMidSync)
                    ? db.loadSnapshot(playlistId)
                    : null;
            final String previousHeadId = (cp != null && !cp.inProgress && !cp.headVideoId.isEmpty()
                    && existingSnap != null && !existingSnap.allVideos.isEmpty())
                    ? cp.headVideoId
                    : "";

            int[] syncedInRun = {0};
            boolean[] finished = {false};
            boolean[] incrementalDone = {false};

            try {
                Map<String, String> headers = AuthUtils.getRequestHeader();
                PlaylistCatalogRequest.fetchPagesFrom(
                        playlistId,
                        resumeToken,
                        startPosition,
                        headers,
                        () -> cancelled.get() || incrementalDone[0],
                        new PlaylistCatalogRequest.PageListener() {
                            @Override
                            public void onPage(String playlistTitle,
                                               List<CatalogItem> pageItems,
                                               int pageNumber,
                                               boolean isComplete,
                                               @Nullable String nextContinuationToken) {
                                if (cancelled.get() || incrementalDone[0]) return;

                                // Fast incremental head check on Page 1 when playlist was synced previously.
                                if (pageNumber == 1 && !resumingMidSync && !previousHeadId.isEmpty() && !pageItems.isEmpty()) {
                                    int matchIdx = -1;
                                    for (int i = 0; i < pageItems.size(); i++) {
                                        if (previousHeadId.equals(pageItems.get(i).videoId)) {
                                            matchIdx = i;
                                            break;
                                        }
                                    }
                                    if (matchIdx >= 0) {
                                        List<CatalogItem> delta = matchIdx == 0
                                                ? new ArrayList<>()
                                                : pageItems.subList(0, matchIdx);
                                        db.prependTopIncrementalPage(playlistId, playlistTitle, delta, syncToken);
                                        String newHead = pageItems.get(0).videoId;
                                        db.saveCheckpoint(playlistId, false, null, 0,
                                                (cp != null ? cp.pagesDone : 1), syncToken, newHead);
                                        PlaylistTagsDatabase.Snapshot snap = db.loadSnapshot(playlistId);
                                        incrementalDone[0] = true;
                                        finished[0] = true;
                                        Utils.runOnMainThread(() -> {
                                            if (!cancelled.get()) {
                                                listener.onSnapshotUpdated(snap, 1, true);
                                            }
                                        });
                                        return;
                                    }
                                }

                                if (!pageItems.isEmpty()) {
                                    if (headVideoHolder[0].isEmpty()) {
                                        headVideoHolder[0] = pageItems.get(0).videoId;
                                    }
                                    db.upsertPage(playlistId, playlistTitle, pageItems, syncToken);
                                    syncedInRun[0] += pageItems.size();
                                }

                                int totalPages = (resumingMidSync ? cp.pagesDone : 0) + pageNumber;
                                int nextPos = startPosition + syncedInRun[0];

                                if (isComplete) {
                                    db.finishSync(playlistId, playlistTitle, syncToken, nextPos, !resumingMidSync);
                                    db.saveCheckpoint(playlistId, false, null, nextPos,
                                            totalPages, syncToken, headVideoHolder[0]);
                                    finished[0] = true;
                                } else {
                                    // Persist resume checkpoint on every page so closing the app never restarts at 0.
                                    db.saveCheckpoint(playlistId, true, nextContinuationToken, nextPos,
                                            totalPages, syncToken, headVideoHolder[0]);
                                }

                                if (isComplete || pageNumber == 1 || (pageNumber % 3 == 0)) {
                                    PlaylistTagsDatabase.Snapshot snap = db.loadSnapshot(playlistId);
                                    Utils.runOnMainThread(() -> {
                                        if (!cancelled.get()) {
                                            listener.onSnapshotUpdated(snap, totalPages, isComplete);
                                        }
                                    });
                                }
                            }

                            @Override
                            public void onError(@Nullable Exception ex) {
                                if (cancelled.get() || incrementalDone[0]) return;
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
                if (!finished[0] && !cancelled.get() && syncedInRun[0] > 0) {
                    PlaylistTagsDatabase.Snapshot snap = db.loadSnapshot(playlistId);
                    Utils.runOnMainThread(() -> listener.onSnapshotUpdated(snap, -1, true));
                }
            }
        });

        return () -> cancelled.set(true);
    }
}
