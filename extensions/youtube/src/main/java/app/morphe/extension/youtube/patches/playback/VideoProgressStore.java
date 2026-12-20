/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playback;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.youtube.patches.PlaylistOptimisticRemover;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase;
import app.morphe.extension.youtube.patches.utils.requests.EditPlaylistRequest;
import app.morphe.extension.youtube.patches.utils.requests.GetPlaylistItemsRequest;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.ShortsPlayerState;
import app.morphe.extension.youtube.shared.VideoState;

/**
 * Tracks watched completion percentages (80% / 90% / 100%) per video across sessions,
 * supports hiding watched videos on Homepage independently of playlist cleanup,
 * and automatically removes completed videos from Watch Later / selected playlists.
 */
public final class VideoProgressStore {

    private static final String PREFS_NAME = "morphe_watched_progress";
    private static final String KEY_ITEMS = "items_json";
    private static final int MAX_TRACKED_VIDEOS = 2500;
    private static final long MIN_RECORD_INTERVAL_MS = 2_000L;
    private static final long MIN_VALID_DURATION_MS = 25_000L;

    private static final Map<String, Integer> PROGRESS_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                    return size() > MAX_TRACKED_VIDEOS;
                }
            });

    private static final Set<String> CLEANED_THIS_SESSION =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    private static volatile boolean loaded;
    private static volatile long lastRecordTickMs;
    @Nullable
    private static volatile String lastTickVideoId;

    static {
        VideoState.getOnChange().addObserver(state -> {
            if (state == VideoState.ENDED) {
                onVideoEnded(
                        VideoInformation.getVideoId(),
                        VideoInformation.getVideoLength()
                );
            }
        });
    }

    private VideoProgressStore() {
    }

    public static int computePercent(long positionMs, long durationMs, boolean ended) {
        if (ended) {
            return 100;
        }
        if (durationMs < MIN_VALID_DURATION_MS || positionMs <= 0L) {
            return 0;
        }
        int pct = (int) Math.min(100L, (positionMs * 100L) / durationMs);
        // Video streams often end 0.5-1.5s before metadata length; treat >=97% as 100%.
        return pct >= 97 ? 100 : pct;
    }

    public static boolean hasReachedThreshold(int observedPercent, int thresholdPercent) {
        int clamped = clampThreshold(thresholdPercent);
        return observedPercent >= clamped;
    }

    public static int clampThreshold(int rawThreshold) {
        if (rawThreshold <= 80) return 80;
        if (rawThreshold <= 90) return 90;
        return 100;
    }

    public static int parseThreshold(@Nullable String raw, int fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return clampThreshold(Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static void onPlaybackProgress(@Nullable String videoId, long positionMs, long durationMs) {
        onProgressInternal(videoId, positionMs, durationMs, false);
    }

    public static void onVideoEnded(@Nullable String videoId, long durationMs) {
        onProgressInternal(videoId, durationMs, durationMs, true);
    }

    private static void onProgressInternal(@Nullable String videoId, long positionMs, long durationMs, boolean ended) {
        if (videoId == null || videoId.isEmpty() || ShortsPlayerState.isOpen()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!ended && videoId.equals(lastTickVideoId) && (now - lastRecordTickMs) < MIN_RECORD_INTERVAL_MS) {
            return;
        }
        lastTickVideoId = videoId;
        lastRecordTickMs = now;

        int pct = computePercent(positionMs, durationMs, ended);
        if (pct < 80) {
            return;
        }

        ensureLoaded();
        Integer prev = PROGRESS_CACHE.get(videoId);
        int updated = prev == null ? pct : Math.max(prev, pct);
        if (prev == null || updated > prev) {
            PROGRESS_CACHE.put(videoId, updated);
            persistAsync();
        }

        if (Settings.WATCHED_CLEANUP_WATCH_LATER.get()) {
            int cleanupThreshold = parseThreshold(Settings.WATCHED_CLEANUP_THRESHOLD.get(), 90);
            if (hasReachedThreshold(updated, cleanupThreshold)) {
                maybeAutoCleanupPlaylists(videoId);
            }
        }
    }

    public static int getMaxPercentWatched(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            return 0;
        }
        ensureLoaded();
        Integer pct = PROGRESS_CACHE.get(videoId);
        return pct != null ? pct : 0;
    }

    public static boolean shouldHideWatchedOnHome(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty() || !Settings.WATCHED_HIDE_HOME_FEED.get()) {
            return false;
        }
        ensureLoaded();
        Integer pct = PROGRESS_CACHE.get(videoId);
        if (pct == null) {
            return false;
        }
        int threshold = parseThreshold(Settings.WATCHED_HIDE_HOME_THRESHOLD.get(), 90);
        return hasReachedThreshold(pct, threshold);
    }

    private static void maybeAutoCleanupPlaylists(String videoId) {
        if (AuthUtils.isNotLoggedIn()) {
            return;
        }
        String cleanupKey = AccountSwitchPlaybackKeeper.getCurrentAccountKey() + "|" + videoId;
        if (!CLEANED_THIS_SESSION.add(cleanupKey)) {
            return;
        }

        List<String> targetPlaylists = new ArrayList<>();
        targetPlaylists.add("WL");
        String extra = Settings.WATCHED_CLEANUP_PLAYLIST_IDS.get();
        if (extra != null && !extra.trim().isEmpty()) {
            for (String raw : extra.split(",")) {
                String clean = raw.trim();
                if (clean.startsWith("VL") && clean.length() > 2) {
                    clean = clean.substring(2);
                }
                if (!clean.isEmpty() && !targetPlaylists.contains(clean)) {
                    targetPlaylists.add(clean);
                }
            }
        }

        final Map<String, String> headers = AuthUtils.getRequestHeader();
        Utils.runOnBackgroundThread(() -> {
            Context app = Utils.getContext();
            for (String playlistId : targetPlaylists) {
                try {
                    Map<String, String> idToSetId = GetPlaylistItemsRequest.fetchVideoIds(playlistId, headers);
                    if (idToSetId == null || !idToSetId.containsKey(videoId)) {
                        continue;
                    }
                    String setVideoId = idToSetId.get(videoId);
                    boolean removed;
                    if (setVideoId != null && !setVideoId.isEmpty()) {
                        removed = EditPlaylistRequest.batchRemove(
                                playlistId, Collections.singletonList(setVideoId), null, headers);
                    } else {
                        removed = EditPlaylistRequest.batchRemove(
                                playlistId, null, Collections.singletonList(videoId), headers);
                    }
                    if (removed) {
                        PlaylistOptimisticRemover.markRemovedSilently(playlistId, videoId);
                        if (app != null) {
                            PlaylistTagsDatabase.getInstance(app).deleteVideosFromCache(playlistId, Collections.singletonList(videoId));
                        }
                        Logger.printDebug(() -> "Auto-removed watched video " + videoId + " from " + playlistId);
                    }
                } catch (Exception ex) {
                    Logger.printDebug(() -> "Auto-cleanup failed for " + playlistId + "/" + videoId + ": " + ex.getMessage());
                }
            }
        });
    }

    private static void ensureLoaded() {
        if (loaded) return;
        synchronized (VideoProgressStore.class) {
            if (loaded) return;
            try {
                Context ctx = Utils.getContext();
                if (ctx == null) return;
                SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String raw = prefs.getString(KEY_ITEMS, "");
                if (raw != null && !raw.isEmpty()) {
                    JSONArray arr = new JSONArray(raw);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String id = o.optString("id");
                        int pct = o.optInt("p", 0);
                        if (!id.isEmpty() && pct >= 80) {
                            PROGRESS_CACHE.put(id, pct);
                        }
                    }
                }
                loaded = true;
            } catch (Exception ex) {
                Logger.printException(() -> "VideoProgressStore load failed", ex);
                loaded = true;
            }
        }
    }

    private static void persistAsync() {
        Utils.runOnBackgroundThread(() -> {
            try {
                Context ctx = Utils.getContext();
                if (ctx == null) return;
                JSONArray arr = new JSONArray();
                synchronized (PROGRESS_CACHE) {
                    for (Map.Entry<String, Integer> entry : PROGRESS_CACHE.entrySet()) {
                        JSONObject o = new JSONObject();
                        o.put("id", entry.getKey());
                        o.put("p", entry.getValue());
                        arr.put(o);
                    }
                }
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_ITEMS, arr.toString())
                        .apply();
            } catch (Exception ex) {
                Logger.printException(() -> "VideoProgressStore persist failed", ex);
            }
        });
    }
}
