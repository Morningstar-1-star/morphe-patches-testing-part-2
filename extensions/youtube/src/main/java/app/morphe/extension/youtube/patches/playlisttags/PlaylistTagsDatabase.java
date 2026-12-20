/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.youtube.patches.playback.AccountSwitchPlaybackKeeper;
import app.morphe.extension.youtube.patches.utils.requests.PlaylistCatalogRequest.CatalogItem;

/**
 * WAL-mode SQLite repository for Watch Later &amp; playlist video catalogs (5,000+ videos),
 * inferred and manual channel categories, user-assigned custom tags, account-isolated sync scopes,
 * and persistent incremental sync checkpoints.
 */
public final class PlaylistTagsDatabase extends SQLiteOpenHelper {

    private static final String DB_NAME = "morphe_playlist_tags.db";
    private static final int DB_VERSION = 4;

    public static final int SORT_DEFAULT = 0;
    public static final int SORT_LONGEST = 1;
    public static final int SORT_SHORTEST = 2;
    public static final int SORT_TITLE_AZ = 3;
    public static final int SORT_OLDEST = 4;

    public static final int DURATION_ALL = 0;
    public static final int DURATION_SHORT_UNDER_5M = 1;
    public static final int DURATION_LONG_OVER_20M = 2;

    public static final class PlaylistMeta {
        public final String playlistId;
        public final String title;
        public final int totalCount;
        public final long lastSyncedMs;

        PlaylistMeta(String playlistId, String title, int totalCount, long lastSyncedMs) {
            this.playlistId = playlistId;
            this.title = title;
            this.totalCount = totalCount;
            this.lastSyncedMs = lastSyncedMs;
        }
    }

    public static final class TaggedVideo {
        public final String videoId;
        public final int position;
        public final String title;
        public final String channelId;
        public final String channelName;
        public final String channelKey;
        public final String thumbnailUrl;
        public final String lengthText;
        public final long lengthSeconds;
        public final String videoInfo;
        public final String autoCategory;
        public final String effectiveCategory;
        public final boolean isChannelOverride;
        public final boolean isVideoOverride;
        public final List<String> customTags;
        public final String setVideoId;
        public final boolean isUnavailable;
        public final String language;
        final String searchLower;

        TaggedVideo(String videoId, int position, String title, String channelId, String channelName,
                    String channelKey, String thumbnailUrl, String lengthText, long lengthSeconds,
                    String videoInfo, String autoCategory, String effectiveCategory,
                    boolean isChannelOverride, boolean isVideoOverride, List<String> customTags,
                    String setVideoId, boolean isUnavailable) {
            this.videoId = videoId;
            this.position = position;
            this.title = title;
            this.channelId = channelId;
            this.channelName = channelName;
            this.channelKey = channelKey;
            this.thumbnailUrl = thumbnailUrl;
            this.lengthText = lengthText;
            this.lengthSeconds = lengthSeconds;
            this.videoInfo = videoInfo;
            this.autoCategory = autoCategory;
            this.effectiveCategory = effectiveCategory;
            this.isChannelOverride = isChannelOverride;
            this.isVideoOverride = isVideoOverride;
            this.customTags = customTags;
            this.setVideoId = setVideoId == null ? "" : setVideoId;
            this.isUnavailable = isUnavailable;
            this.language = PlaylistCategorizer.detectLanguage(title, channelName);

            StringBuilder sb = new StringBuilder(title.length() + channelName.length() + effectiveCategory.length() + 24);
            sb.append(title.toLowerCase(Locale.ROOT)).append('\n')
                    .append(channelName.toLowerCase(Locale.ROOT)).append('\n')
                    .append(effectiveCategory.toLowerCase(Locale.ROOT));
            for (String tag : customTags) {
                sb.append('\n').append(tag.toLowerCase(Locale.ROOT));
            }
            this.searchLower = sb.toString();
        }
    }

    public static final class ChannelSummary {
        public final String channelKey;
        public final String channelId;
        public final String channelName;
        public final int videoCount;
        public final String effectiveCategory;
        public final boolean isManualOverride;

        ChannelSummary(String channelKey, String channelId, String channelName, int videoCount,
                       String effectiveCategory, boolean isManualOverride) {
            this.channelKey = channelKey;
            this.channelId = channelId;
            this.channelName = channelName;
            this.videoCount = videoCount;
            this.effectiveCategory = effectiveCategory;
            this.isManualOverride = isManualOverride;
        }
    }

    public static final class Snapshot {
        public final PlaylistMeta meta;
        public final List<TaggedVideo> allVideos;
        public final Map<String, Integer> categoryCounts;
        public final List<ChannelSummary> channels;
        public final List<String> customTagNames;
        public final Set<String> customTagSet;

        Snapshot(PlaylistMeta meta,
                 List<TaggedVideo> allVideos,
                 Map<String, Integer> categoryCounts,
                 List<ChannelSummary> channels,
                 List<String> customTagNames) {
            this.meta = meta;
            this.allVideos = allVideos;
            this.categoryCounts = categoryCounts;
            this.channels = channels;
            this.customTagNames = customTagNames;
            this.customTagSet = new LinkedHashSet<>(customTagNames);
        }

        public int countForFilter(String filterKey) {
            if (filterKey == null || filterKey.isEmpty() || PlaylistCategorizer.CATEGORY_ALL.equals(filterKey)) {
                return allVideos.size();
            }
            if (!filterKey.startsWith(PlaylistCategorizer.GROUP_PREFIX)) {
                Integer c = categoryCounts.get(filterKey);
                return c == null ? 0 : c;
            }
            int count = 0;
            for (int i = 0, len = allVideos.size(); i < len; i++) {
                TaggedVideo v = allVideos.get(i);
                if (PlaylistCategorizer.matchesFilter(filterKey, v.effectiveCategory, v.customTags, customTagSet)) {
                    count++;
                }
            }
            return count;
        }

        public List<TaggedVideo> filterVideos(String query,
                                              String selectedCategoryOrTag,
                                              @Nullable String selectedChannelKey,
                                              int durationFilter,
                                              int sortMode) {
            return filterVideos(query, selectedCategoryOrTag, selectedChannelKey,
                    durationFilter, PlaylistCategorizer.LANG_ALL, sortMode);
        }

        public List<TaggedVideo> filterVideos(String query,
                                              String selectedCategoryOrTag,
                                              @Nullable String selectedChannelKey,
                                              int durationFilter,
                                              String languageFilter,
                                              int sortMode) {
            String[] terms = parseSearchTerms(query);
            boolean filterAll = selectedCategoryOrTag == null
                    || selectedCategoryOrTag.isEmpty()
                    || PlaylistCategorizer.CATEGORY_ALL.equals(selectedCategoryOrTag);
            boolean hasChannelFilter = selectedChannelKey != null && !selectedChannelKey.isEmpty();
            boolean filterLang = languageFilter != null
                    && !languageFilter.isEmpty()
                    && !PlaylistCategorizer.LANG_ALL.equals(languageFilter);

            List<TaggedVideo> out = new ArrayList<>(allVideos.size());
            for (int i = 0, len = allVideos.size(); i < len; i++) {
                TaggedVideo v = allVideos.get(i);
                if (hasChannelFilter && !selectedChannelKey.equals(v.channelKey)) {
                    continue;
                }
                if (!filterAll && !PlaylistCategorizer.matchesFilter(
                        selectedCategoryOrTag, v.effectiveCategory, v.customTags, customTagSet)) {
                    continue;
                }
                if (filterLang && !languageFilter.equalsIgnoreCase(v.language)) {
                    continue;
                }
                if (durationFilter == DURATION_SHORT_UNDER_5M && (v.lengthSeconds <= 0 || v.lengthSeconds >= 300)) {
                    continue;
                }
                if (durationFilter == DURATION_LONG_OVER_20M && v.lengthSeconds < 1200) {
                    continue;
                }
                if (terms.length > 0 && !matchesAllTerms(v.searchLower, terms)) {
                    continue;
                }
                out.add(v);
            }

            switch (sortMode) {
                case SORT_LONGEST -> out.sort((a, b) -> {
                    int cmp = Long.compare(b.lengthSeconds, a.lengthSeconds);
                    return cmp != 0 ? cmp : Integer.compare(a.position, b.position);
                });
                case SORT_SHORTEST -> out.sort((a, b) -> {
                    long la = a.lengthSeconds > 0 ? a.lengthSeconds : Long.MAX_VALUE;
                    long lb = b.lengthSeconds > 0 ? b.lengthSeconds : Long.MAX_VALUE;
                    int cmp = Long.compare(la, lb);
                    return cmp != 0 ? cmp : Integer.compare(a.position, b.position);
                });
                case SORT_TITLE_AZ -> out.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
                case SORT_OLDEST -> out.sort((a, b) -> Integer.compare(b.position, a.position));
                default -> {
                    // Already ordered by position ASC from SQLite.
                }
            }
            return out;
        }

        public List<ChannelSummary> filterChannels(String query, String selectedCategoryOrTag) {
            String[] terms = parseSearchTerms(query);
            boolean filterAll = selectedCategoryOrTag == null
                    || selectedCategoryOrTag.isEmpty()
                    || PlaylistCategorizer.CATEGORY_ALL.equals(selectedCategoryOrTag);

            List<ChannelSummary> out = new ArrayList<>(channels.size());
            for (int i = 0, len = channels.size(); i < len; i++) {
                ChannelSummary c = channels.get(i);
                if (!filterAll && !PlaylistCategorizer.matchesFilter(
                        selectedCategoryOrTag, c.effectiveCategory, Collections.emptyList(), customTagSet)) {
                    continue;
                }
                if (terms.length > 0) {
                    String searchable = (c.channelName + "\n" + c.effectiveCategory).toLowerCase(Locale.ROOT);
                    if (!matchesAllTerms(searchable, terms)) {
                        continue;
                    }
                }
                out.add(c);
            }
            return out;
        }

        public List<TaggedVideo> getUnavailableVideos() {
            List<TaggedVideo> out = new ArrayList<>();
            for (int i = 0, len = allVideos.size(); i < len; i++) {
                TaggedVideo v = allVideos.get(i);
                if (v.isUnavailable || PlaylistCategorizer.CAT_UNAVAILABLE.equals(v.effectiveCategory)) {
                    out.add(v);
                }
            }
            return out;
        }
    }

    public static final class SyncCheckpoint {
        public final String scopedPlaylistId;
        public final boolean inProgress;
        public final String continuationToken;
        public final int nextPosition;
        public final int pagesDone;
        public final long activeSyncToken;
        public final String headVideoId;
        public final long updatedMs;

        SyncCheckpoint(String scopedPlaylistId, boolean inProgress, String continuationToken,
                       int nextPosition, int pagesDone, long activeSyncToken,
                       String headVideoId, long updatedMs) {
            this.scopedPlaylistId = scopedPlaylistId;
            this.inProgress = inProgress;
            this.continuationToken = continuationToken;
            this.nextPosition = nextPosition;
            this.pagesDone = pagesDone;
            this.activeSyncToken = activeSyncToken;
            this.headVideoId = headVideoId;
            this.updatedMs = updatedMs;
        }
    }

    @Nullable
    private static volatile PlaylistTagsDatabase instance;

    public static PlaylistTagsDatabase getInstance(@NonNull Context context) {
        PlaylistTagsDatabase current = instance;
        if (current != null) return current;
        synchronized (PlaylistTagsDatabase.class) {
            if (instance == null) {
                instance = new PlaylistTagsDatabase(context.getApplicationContext());
            }
            return instance;
        }
    }

    private PlaylistTagsDatabase(@NonNull Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("""
                CREATE TABLE IF NOT EXISTS playlists (
                    playlist_id TEXT PRIMARY KEY,
                    title TEXT NOT NULL DEFAULT '',
                    total_count INTEGER NOT NULL DEFAULT 0,
                    last_synced_ms INTEGER NOT NULL DEFAULT 0
                )
                """);
        db.execSQL("""
                CREATE TABLE IF NOT EXISTS playlist_videos (
                    playlist_id TEXT NOT NULL,
                    video_id TEXT NOT NULL,
                    position INTEGER NOT NULL,
                    title TEXT NOT NULL,
                    channel_id TEXT NOT NULL DEFAULT '',
                    channel_name TEXT NOT NULL DEFAULT '',
                    channel_key TEXT NOT NULL DEFAULT '',
                    thumbnail_url TEXT NOT NULL DEFAULT '',
                    length_text TEXT NOT NULL DEFAULT '',
                    length_seconds INTEGER NOT NULL DEFAULT 0,
                    video_info TEXT NOT NULL DEFAULT '',
                    auto_category TEXT NOT NULL DEFAULT 'Other',
                    set_video_id TEXT NOT NULL DEFAULT '',
                    is_unavailable INTEGER NOT NULL DEFAULT 0,
                    sync_token INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (playlist_id, video_id)
                )
                """);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_pv_playlist_pos ON playlist_videos (playlist_id, position)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_pv_channel ON playlist_videos (playlist_id, channel_key)");

        db.execSQL("""
                CREATE TABLE IF NOT EXISTS sync_checkpoints (
                    playlist_key TEXT PRIMARY KEY,
                    in_progress INTEGER NOT NULL DEFAULT 0,
                    continuation_token TEXT NOT NULL DEFAULT '',
                    next_position INTEGER NOT NULL DEFAULT 0,
                    pages_done INTEGER NOT NULL DEFAULT 0,
                    active_sync_token INTEGER NOT NULL DEFAULT 0,
                    head_video_id TEXT NOT NULL DEFAULT '',
                    updated_ms INTEGER NOT NULL DEFAULT 0
                )
                """);

        db.execSQL("""
                CREATE TABLE IF NOT EXISTS channel_categories (
                    channel_key TEXT PRIMARY KEY,
                    channel_id TEXT NOT NULL DEFAULT '',
                    channel_name TEXT NOT NULL DEFAULT '',
                    category TEXT NOT NULL,
                    updated_ms INTEGER NOT NULL DEFAULT 0
                )
                """);
        db.execSQL("""
                CREATE TABLE IF NOT EXISTS video_overrides (
                    video_id TEXT PRIMARY KEY,
                    custom_category TEXT NOT NULL DEFAULT '',
                    custom_tags TEXT NOT NULL DEFAULT '',
                    updated_ms INTEGER NOT NULL DEFAULT 0
                )
                """);
        db.execSQL("""
                CREATE TABLE IF NOT EXISTS custom_tag_channel_rules (
                    tag_name TEXT NOT NULL,
                    channel_pattern TEXT NOT NULL,
                    updated_ms INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (tag_name, channel_pattern)
                )
                """);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 3) {
            try {
                db.execSQL("ALTER TABLE playlist_videos ADD COLUMN set_video_id TEXT NOT NULL DEFAULT ''");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("ALTER TABLE playlist_videos ADD COLUMN is_unavailable INTEGER NOT NULL DEFAULT 0");
            } catch (Exception ignored) {
            }
            db.execSQL("""
                    CREATE TABLE IF NOT EXISTS sync_checkpoints (
                        playlist_key TEXT PRIMARY KEY,
                        in_progress INTEGER NOT NULL DEFAULT 0,
                        continuation_token TEXT NOT NULL DEFAULT '',
                        next_position INTEGER NOT NULL DEFAULT 0,
                        pages_done INTEGER NOT NULL DEFAULT 0,
                        active_sync_token INTEGER NOT NULL DEFAULT 0,
                        head_video_id TEXT NOT NULL DEFAULT '',
                        updated_ms INTEGER NOT NULL DEFAULT 0
                    )
                    """);
        }
        if (oldVersion < 4) {
            db.execSQL("""
                    CREATE TABLE IF NOT EXISTS custom_tag_channel_rules (
                        tag_name TEXT NOT NULL,
                        channel_pattern TEXT NOT NULL,
                        updated_ms INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (tag_name, channel_pattern)
                    )
                    """);
            reclassifyAllVideos(db);
        }
    }

    public static final class ChannelTagRule {
        public final String tagName;
        public final String channelPattern;

        public ChannelTagRule(String tagName, String channelPattern) {
            this.tagName = tagName;
            this.channelPattern = channelPattern;
        }
    }

    public void addChannelTagRule(String tagName, String channelPattern) {
        String tag = tagName == null ? "" : tagName.trim();
        String pat = channelPattern == null ? "" : channelPattern.trim();
        if (tag.isEmpty() || pat.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("tag_name", tag);
        cv.put("channel_pattern", pat);
        cv.put("updated_ms", System.currentTimeMillis());
        db.insertWithOnConflict("custom_tag_channel_rules", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void removeChannelTagRule(String tagName, String channelPattern) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("custom_tag_channel_rules", "tag_name=? AND channel_pattern=?",
                new String[]{tagName, channelPattern});
    }

    public List<ChannelTagRule> getChannelTagRules() {
        List<ChannelTagRule> rules = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT tag_name, channel_pattern FROM custom_tag_channel_rules ORDER BY tag_name ASC, channel_pattern ASC",
                null)) {
            while (c.moveToNext()) {
                String t = safeStr(c.getString(0)).trim();
                String p = safeStr(c.getString(1)).trim();
                if (!t.isEmpty() && !p.isEmpty()) {
                    rules.add(new ChannelTagRule(t, p));
                }
            }
        }
        return rules;
    }

    public void reclassifyAll() {
        reclassifyAllVideos(getWritableDatabase());
    }

    public void moveVideoPosition(String playlistId, String videoId, int delta) {
        if (playlistId == null || videoId == null || delta == 0) return;
        SQLiteDatabase db = getWritableDatabase();
        List<String> ids = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT video_id FROM playlist_videos WHERE playlist_id=? ORDER BY position ASC",
                new String[]{playlistId})) {
            while (c.moveToNext()) {
                ids.add(safeStr(c.getString(0)));
            }
        }
        int idx = ids.indexOf(videoId);
        if (idx < 0) return;
        int target = Math.max(0, Math.min(ids.size() - 1, idx + delta));
        if (target == idx) return;
        String moved = ids.remove(idx);
        ids.add(target, moved);
        db.beginTransaction();
        try {
            for (int i = 0; i < ids.size(); i++) {
                ContentValues cv = new ContentValues();
                cv.put("position", i);
                db.update("playlist_videos", cv, "playlist_id=? AND video_id=?",
                        new String[]{playlistId, ids.get(i)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static void reclassifyAllVideos(SQLiteDatabase db) {
        List<String[]> updates = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT playlist_id, video_id, title, channel_name, length_seconds, video_info FROM playlist_videos", null)) {
            while (c.moveToNext()) {
                String pid = safeStr(c.getString(0));
                String vid = safeStr(c.getString(1));
                String title = safeStr(c.getString(2));
                String ch = safeStr(c.getString(3));
                long lenSec = c.getLong(4);
                String info = safeStr(c.getString(5));
                String newAuto = PlaylistCategorizer.categorizeVideo(title, ch, lenSec, info);
                updates.add(new String[]{newAuto, pid, vid});
            }
        }
        if (updates.isEmpty()) return;
        db.beginTransactionNonExclusive();
        try {
            ContentValues cv = new ContentValues();
            for (int i = 0, len = updates.size(); i < len; i++) {
                String[] u = updates.get(i);
                cv.clear();
                cv.put("auto_category", u[0]);
                db.update("playlist_videos", cv, "playlist_id=? AND video_id=?", new String[]{u[1], u[2]});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public static String currentAccountScopeKey() {
        String acct = AccountSwitchPlaybackKeeper.getCurrentAccountKey();
        String pageId = "";
        try {
            Map<String, String> headers = AuthUtils.getRequestHeader();
            if (headers != null) {
                String pid = headers.get("X-Goog-PageId");
                if (pid != null) pageId = pid;
            }
        } catch (Exception ignored) {
        }
        return acct + "::" + pageId;
    }

    public static String scopeKeyFor(String rawPlaylistId) {
        return currentAccountScopeKey() + "::" + safeStr(rawPlaylistId);
    }

    @Nullable
    public SyncCheckpoint loadCheckpoint(String rawPlaylistId) {
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT in_progress, continuation_token, next_position, pages_done, active_sync_token, head_video_id, updated_ms "
                        + "FROM sync_checkpoints WHERE playlist_key=?",
                new String[]{scoped})) {
            if (c.moveToFirst()) {
                return new SyncCheckpoint(
                        scoped,
                        c.getInt(0) != 0,
                        safeStr(c.getString(1)),
                        c.getInt(2),
                        c.getInt(3),
                        c.getLong(4),
                        safeStr(c.getString(5)),
                        c.getLong(6)
                );
            }
        }
        return null;
    }

    public void saveCheckpoint(String rawPlaylistId,
                               boolean inProgress,
                               @Nullable String continuationToken,
                               int nextPosition,
                               int pagesDone,
                               long activeSyncToken,
                               @Nullable String headVideoId) {
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("playlist_key", scoped);
        cv.put("in_progress", inProgress ? 1 : 0);
        cv.put("continuation_token", safeStr(continuationToken));
        cv.put("next_position", nextPosition);
        cv.put("pages_done", pagesDone);
        cv.put("active_sync_token", activeSyncToken);
        cv.put("head_video_id", safeStr(headVideoId));
        cv.put("updated_ms", System.currentTimeMillis());
        db.insertWithOnConflict("sync_checkpoints", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void clearCheckpoint(String rawPlaylistId) {
        String scoped = scopeKeyFor(rawPlaylistId);
        getWritableDatabase().delete("sync_checkpoints", "playlist_key=?", new String[]{scoped});
    }

    public void deleteVideosFromCache(String rawPlaylistId, Collection<String> videoIds) {
        if (videoIds == null || videoIds.isEmpty()) return;
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            for (String vid : videoIds) {
                if (vid == null || vid.isEmpty()) continue;
                db.delete("playlist_videos", "playlist_id=? AND video_id=?", new String[]{scoped, vid});
                db.delete("playlist_videos", "playlist_id=? AND video_id=?", new String[]{rawPlaylistId, vid});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void prependTopIncrementalPage(String rawPlaylistId,
                                          String playlistTitle,
                                          List<CatalogItem> newTopItems,
                                          long syncToken) {
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            int shift = newTopItems.size();
            if (shift > 0) {
                db.execSQL("UPDATE playlist_videos SET position = position + ? WHERE playlist_id = ?",
                        new Object[]{shift, scoped});
                ContentValues cv = new ContentValues();
                for (int i = 0; i < newTopItems.size(); i++) {
                    CatalogItem item = newTopItems.get(i);
                    String channelKey = PlaylistCategorizer.normalizeChannelKey(item.channelId, item.channelName);
                    String autoCategory = item.isUnavailable
                            ? PlaylistCategorizer.CAT_UNAVAILABLE
                            : PlaylistCategorizer.categorizeVideo(item.title, item.channelName, item.lengthSeconds, item.videoInfo);
                    cv.clear();
                    cv.put("playlist_id", scoped);
                    cv.put("video_id", item.videoId);
                    cv.put("position", i);
                    cv.put("title", item.title);
                    cv.put("channel_id", item.channelId);
                    cv.put("channel_name", item.channelName);
                    cv.put("channel_key", channelKey);
                    cv.put("thumbnail_url", item.thumbnailUrl);
                    cv.put("length_text", item.lengthText);
                    cv.put("length_seconds", item.lengthSeconds);
                    cv.put("video_info", item.videoInfo);
                    cv.put("auto_category", autoCategory);
                    cv.put("set_video_id", item.setVideoId);
                    cv.put("is_unavailable", item.isUnavailable ? 1 : 0);
                    cv.put("sync_token", syncToken);
                    db.insertWithOnConflict("playlist_videos", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            ContentValues pVal = new ContentValues();
            pVal.put("playlist_id", scoped);
            if (!playlistTitle.isEmpty()) pVal.put("title", playlistTitle);
            pVal.put("last_synced_ms", System.currentTimeMillis());
            db.update("playlists", pVal, "playlist_id=?", new String[]{scoped});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void upsertPage(String rawPlaylistId,
                           String playlistTitle,
                           List<CatalogItem> items,
                           long syncToken) {
        if (items.isEmpty()) return;
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            if (!playlistTitle.isEmpty()) {
                ContentValues pVal = new ContentValues();
                pVal.put("playlist_id", scoped);
                pVal.put("title", playlistTitle);
                db.insertWithOnConflict("playlists", null, pVal, SQLiteDatabase.CONFLICT_IGNORE);
                ContentValues titleUpdate = new ContentValues();
                titleUpdate.put("title", playlistTitle);
                db.update("playlists", titleUpdate, "playlist_id=?", new String[]{scoped});
            }

            ContentValues cv = new ContentValues();
            for (int i = 0, len = items.size(); i < len; i++) {
                CatalogItem item = items.get(i);
                String title = item.title;
                String channelId = item.channelId;
                String channelName = item.channelName;
                String channelKey = PlaylistCategorizer.normalizeChannelKey(channelId, channelName);
                String thumbnailUrl = item.thumbnailUrl;
                String lengthText = item.lengthText;
                long lengthSeconds = item.lengthSeconds;
                String videoInfo = item.videoInfo;
                String autoCategory = item.isUnavailable
                        ? PlaylistCategorizer.CAT_UNAVAILABLE
                        : PlaylistCategorizer.categorizeVideo(title, channelName, lengthSeconds, videoInfo);

                // Preserve previously cached real metadata if YouTube later marks the video Deleted/Private/Unavailable.
                if (item.isUnavailable) {
                    try (Cursor prev = db.rawQuery(
                            "SELECT title, channel_id, channel_name, channel_key, thumbnail_url, length_text, length_seconds, video_info, auto_category "
                                    + "FROM playlist_videos WHERE playlist_id=? AND video_id=? LIMIT 1",
                            new String[]{scoped, item.videoId})) {
                        if (prev.moveToFirst()) {
                            String prevTitle = prev.getString(0);
                            if (prevTitle != null && !prevTitle.isEmpty() && !isUnavailablePlaceholder(prevTitle)) {
                                String statusLabel = (title != null && !title.isEmpty()) ? title : "Unavailable";
                                title = prevTitle.contains("[") ? prevTitle : (prevTitle + " [" + statusLabel + "]");
                                channelId = nonEmptyOr(prev.getString(1), channelId);
                                channelName = nonEmptyOr(prev.getString(2), channelName);
                                channelKey = nonEmptyOr(prev.getString(3), channelKey);
                                thumbnailUrl = nonEmptyOr(prev.getString(4), thumbnailUrl);
                                lengthText = nonEmptyOr(prev.getString(5), lengthText);
                                if (prev.getLong(6) > 0) lengthSeconds = prev.getLong(6);
                                videoInfo = nonEmptyOr(prev.getString(7), videoInfo);
                                String prevCat = prev.getString(8);
                                if (prevCat != null && !prevCat.isEmpty()) {
                                    autoCategory = prevCat;
                                }
                            }
                        }
                    }
                }

                cv.clear();
                cv.put("playlist_id", scoped);
                cv.put("video_id", item.videoId);
                cv.put("position", item.position);
                cv.put("title", title);
                cv.put("channel_id", channelId);
                cv.put("channel_name", channelName);
                cv.put("channel_key", channelKey);
                cv.put("thumbnail_url", thumbnailUrl);
                cv.put("length_text", lengthText);
                cv.put("length_seconds", lengthSeconds);
                cv.put("video_info", videoInfo);
                cv.put("auto_category", autoCategory);
                cv.put("set_video_id", item.setVideoId);
                cv.put("is_unavailable", item.isUnavailable ? 1 : 0);
                cv.put("sync_token", syncToken);
                db.insertWithOnConflict("playlist_videos", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void finishSync(String rawPlaylistId, String playlistTitle, long syncToken, int totalSynced, boolean pruneStaleTail) {
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            if (pruneStaleTail && totalSynced > 0 && syncToken > 0L) {
                db.delete("playlist_videos",
                        "playlist_id=? AND sync_token<>?",
                        new String[]{scoped, Long.toString(syncToken)});
            }
            ContentValues pVal = new ContentValues();
            pVal.put("playlist_id", scoped);
            pVal.put("title", playlistTitle == null ? "" : playlistTitle);
            pVal.put("total_count", totalSynced);
            pVal.put("last_synced_ms", System.currentTimeMillis());
            db.insertWithOnConflict("playlists", null, pVal, SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void setChannelCategory(String channelKey, String channelId, String channelName, @Nullable String category) {
        if (channelKey == null || channelKey.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        if (category == null || category.trim().isEmpty()) {
            db.delete("channel_categories", "channel_key=?", new String[]{channelKey});
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put("channel_key", channelKey);
        cv.put("channel_id", channelId == null ? "" : channelId);
        cv.put("channel_name", channelName == null ? "" : channelName);
        cv.put("category", category.trim());
        cv.put("updated_ms", System.currentTimeMillis());
        db.insertWithOnConflict("channel_categories", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void setVideoCategoryOverride(String videoId, @Nullable String category) {
        if (videoId == null || videoId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        String existingTags = getVideoCustomTagsRaw(db, videoId);
        String cleanCat = category == null ? "" : category.trim();
        upsertVideoOverride(db, videoId, cleanCat, existingTags);
    }

    public void setVideoCustomTags(String videoId, List<String> tags) {
        if (videoId == null || videoId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        String existingCategory = getVideoCategoryOverrideRaw(db, videoId);
        String joined = joinUniqueTags(tags);
        upsertVideoOverride(db, videoId, existingCategory, joined);
    }

    private static void upsertVideoOverride(SQLiteDatabase db, String videoId, String category, String tagsRaw) {
        if (category.isEmpty() && tagsRaw.isEmpty()) {
            db.delete("video_overrides", "video_id=?", new String[]{videoId});
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put("video_id", videoId);
        cv.put("custom_category", category);
        cv.put("custom_tags", tagsRaw);
        cv.put("updated_ms", System.currentTimeMillis());
        db.insertWithOnConflict("video_overrides", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static String getVideoCustomTagsRaw(SQLiteDatabase db, String videoId) {
        try (Cursor c = db.rawQuery("SELECT custom_tags FROM video_overrides WHERE video_id=?", new String[]{videoId})) {
            return c.moveToFirst() ? safeStr(c.getString(0)) : "";
        }
    }

    private static String getVideoCategoryOverrideRaw(SQLiteDatabase db, String videoId) {
        try (Cursor c = db.rawQuery("SELECT custom_category FROM video_overrides WHERE video_id=?", new String[]{videoId})) {
            return c.moveToFirst() ? safeStr(c.getString(0)) : "";
        }
    }

    public List<String> getAllKnownTagNames() {
        Set<String> tags = new LinkedHashSet<>(PlaylistCategorizer.BUILTIN_CATEGORIES);
        tags.remove(PlaylistCategorizer.CATEGORY_OTHER);
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT DISTINCT category FROM channel_categories", null)) {
            while (c.moveToNext()) {
                String cat = safeStr(c.getString(0)).trim();
                if (!cat.isEmpty()) tags.add(cat);
            }
        }
        try (Cursor c = db.rawQuery("SELECT custom_category, custom_tags FROM video_overrides", null)) {
            while (c.moveToNext()) {
                String cat = safeStr(c.getString(0)).trim();
                if (!cat.isEmpty()) tags.add(cat);
                for (String t : parseCustomTags(safeStr(c.getString(1)))) {
                    tags.add(t);
                }
            }
        }
        return new ArrayList<>(tags);
    }

    public Snapshot loadSnapshot(String rawPlaylistId) {
        String scoped = scopeKeyFor(rawPlaylistId);
        SQLiteDatabase db = getReadableDatabase();
        PlaylistMeta meta = loadMeta(db, scoped);
        String queryKey = scoped;
        if (meta.totalCount == 0 && meta.lastSyncedMs == 0L) {
            PlaylistMeta legacy = loadMeta(db, rawPlaylistId);
            if (legacy.totalCount > 0 && "default::".equals(currentAccountScopeKey())) {
                meta = legacy;
                queryKey = rawPlaylistId;
            }
        }

        Map<String, String> manualChannelCats = loadChannelCategoryMap(db);
        Map<String, VideoOverride> videoOverrides = loadVideoOverridesMap(db);

        List<RawRow> rawRows = new ArrayList<>(Math.max(meta.totalCount, 32));
        Map<String, Map<String, Integer>> channelAutoCounts = new HashMap<>();

        try (Cursor c = db.rawQuery(
                "SELECT video_id, position, title, channel_id, channel_name, channel_key, "
                        + "thumbnail_url, length_text, length_seconds, video_info, auto_category, set_video_id, is_unavailable "
                        + "FROM playlist_videos WHERE playlist_id=? ORDER BY position ASC",
                new String[]{queryKey})) {
            while (c.moveToNext()) {
                boolean unavail = c.getInt(12) != 0;
                String storedAuto = safeStr(c.getString(10));
                String resolvedAuto = unavail
                        ? PlaylistCategorizer.CAT_UNAVAILABLE
                        : ((storedAuto.isEmpty() || PlaylistCategorizer.CATEGORY_OTHER.equals(storedAuto))
                        ? PlaylistCategorizer.categorizeVideo(safeStr(c.getString(2)), safeStr(c.getString(4)), c.getLong(8), safeStr(c.getString(9)))
                        : storedAuto);
                RawRow row = new RawRow(
                        safeStr(c.getString(0)),
                        c.getInt(1),
                        safeStr(c.getString(2)),
                        safeStr(c.getString(3)),
                        safeStr(c.getString(4)),
                        safeStr(c.getString(5)),
                        safeStr(c.getString(6)),
                        safeStr(c.getString(7)),
                        c.getLong(8),
                        safeStr(c.getString(9)),
                        resolvedAuto,
                        safeStr(c.getString(11)),
                        unavail
                );
                rawRows.add(row);
                if (!row.channelKey.isEmpty() && !PlaylistCategorizer.CATEGORY_OTHER.equals(row.autoCategory)
                        && !PlaylistCategorizer.CAT_UNAVAILABLE.equals(row.autoCategory)) {
                    Map<String, Integer> counts = channelAutoCounts.computeIfAbsent(row.channelKey, k -> new HashMap<>());
                    counts.put(row.autoCategory, counts.getOrDefault(row.autoCategory, 0) + 1);
                }
            }
        }

        Map<String, String> inferredChannelCats = PlaylistCategorizer.inferChannelCategories(channelAutoCounts);
        List<ChannelTagRule> channelTagRules = getChannelTagRules();

        List<TaggedVideo> videos = new ArrayList<>(rawRows.size());
        Map<String, Integer> categoryCounts = new LinkedHashMap<>();
        categoryCounts.put(PlaylistCategorizer.CATEGORY_ALL, rawRows.size());

        Map<String, ChannelAcc> channelAccs = new HashMap<>();
        Set<String> customTagNames = new LinkedHashSet<>();

        for (int i = 0, len = rawRows.size(); i < len; i++) {
            RawRow r = rawRows.get(i);
            VideoOverride vo = videoOverrides.get(r.videoId);
            String manualChannelCat = manualChannelCats.get(r.channelKey);
            String inferredChannelCat = inferredChannelCats.get(r.channelKey);

            String effectiveCategory;
            boolean isVideoOverride = false;
            boolean isChannelOverride = false;

            if (vo != null && !vo.category.isEmpty()) {
                effectiveCategory = vo.category;
                isVideoOverride = true;
            } else if (manualChannelCat != null && !manualChannelCat.isEmpty()) {
                effectiveCategory = manualChannelCat;
                isChannelOverride = true;
            } else if (!PlaylistCategorizer.CATEGORY_OTHER.equals(r.autoCategory) && !r.autoCategory.isEmpty()) {
                effectiveCategory = r.autoCategory;
            } else if (inferredChannelCat != null && !inferredChannelCat.isEmpty()) {
                effectiveCategory = inferredChannelCat;
            } else {
                effectiveCategory = PlaylistCategorizer.CATEGORY_OTHER;
            }

            List<String> baseTags = vo == null ? Collections.emptyList() : vo.tags;
            List<String> customTags = baseTags;
            if (!channelTagRules.isEmpty()) {
                String chLower = r.channelName.toLowerCase(Locale.ROOT);
                String chKeyLower = r.channelKey.toLowerCase(Locale.ROOT);
                List<String> merged = null;
                for (int ri = 0, rn = channelTagRules.size(); ri < rn; ri++) {
                    ChannelTagRule rule = channelTagRules.get(ri);
                    String patLower = rule.channelPattern.toLowerCase(Locale.ROOT);
                    if (chLower.contains(patLower) || chKeyLower.equals(patLower)) {
                        if (merged == null) {
                            merged = new ArrayList<>(baseTags);
                        }
                        boolean exists = false;
                        for (String existing : merged) {
                            if (existing.equalsIgnoreCase(rule.tagName)) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            merged.add(rule.tagName);
                        }
                    }
                }
                if (merged != null) {
                    customTags = Collections.unmodifiableList(merged);
                }
            }
            for (String tag : customTags) {
                customTagNames.add(tag);
            }

            videos.add(new TaggedVideo(
                    r.videoId, r.position, r.title, r.channelId, r.channelName, r.channelKey,
                    r.thumbnailUrl, r.lengthText, r.lengthSeconds, r.videoInfo, r.autoCategory,
                    effectiveCategory, isChannelOverride, isVideoOverride, customTags,
                    r.setVideoId, r.isUnavailable
            ));

            categoryCounts.put(effectiveCategory, categoryCounts.getOrDefault(effectiveCategory, 0) + 1);
            for (String tag : customTags) {
                if (!tag.equals(effectiveCategory)) {
                    categoryCounts.put(tag, categoryCounts.getOrDefault(tag, 0) + 1);
                }
            }

            if (!r.channelKey.isEmpty()) {
                ChannelAcc acc = channelAccs.get(r.channelKey);
                if (acc == null) {
                    acc = new ChannelAcc(r.channelKey, r.channelId, r.channelName, manualChannelCat);
                    channelAccs.put(r.channelKey, acc);
                }
                acc.count++;
                if (!PlaylistCategorizer.CATEGORY_OTHER.equals(effectiveCategory)) {
                    acc.catVotes.put(effectiveCategory, acc.catVotes.getOrDefault(effectiveCategory, 0) + 1);
                }
            }
        }

        List<ChannelSummary> channels = new ArrayList<>(channelAccs.size());
        for (ChannelAcc acc : channelAccs.values()) {
            String chCat = acc.manualCategory;
            if (chCat == null || chCat.isEmpty()) {
                chCat = inferredChannelCats.get(acc.channelKey);
            }
            if (chCat == null || chCat.isEmpty()) {
                chCat = topVote(acc.catVotes);
            }
            channels.add(new ChannelSummary(
                    acc.channelKey,
                    acc.channelId,
                    acc.channelName.isEmpty() ? acc.channelKey : acc.channelName,
                    acc.count,
                    chCat,
                    acc.manualCategory != null && !acc.manualCategory.isEmpty()
            ));
        }
        channels.sort((a, b) -> {
            int cmp = Integer.compare(b.videoCount, a.videoCount);
            return cmp != 0 ? cmp : a.channelName.compareToIgnoreCase(b.channelName);
        });

        PlaylistMeta resolvedMeta = new PlaylistMeta(
                rawPlaylistId,
                meta.title,
                rawRows.size(),
                meta.lastSyncedMs
        );
        return new Snapshot(resolvedMeta, videos, sortCategoryCounts(categoryCounts), channels, new ArrayList<>(customTagNames));
    }

    public String exportOverridesJson() throws JSONException {
        SQLiteDatabase db = getReadableDatabase();
        JSONObject root = new JSONObject();
        root.put("version", 1);
        root.put("exportedAt", System.currentTimeMillis());

        JSONArray chArr = new JSONArray();
        try (Cursor c = db.rawQuery("SELECT channel_key, channel_id, channel_name, category FROM channel_categories", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("key", safeStr(c.getString(0)));
                o.put("id", safeStr(c.getString(1)));
                o.put("name", safeStr(c.getString(2)));
                o.put("category", safeStr(c.getString(3)));
                chArr.put(o);
            }
        }
        root.put("channels", chArr);

        JSONArray vArr = new JSONArray();
        try (Cursor c = db.rawQuery("SELECT video_id, custom_category, custom_tags FROM video_overrides", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("videoId", safeStr(c.getString(0)));
                o.put("category", safeStr(c.getString(1)));
                o.put("tags", safeStr(c.getString(2)));
                vArr.put(o);
            }
        }
        root.put("videos", vArr);
        return root.toString(2);
    }

    public int importOverridesJson(String jsonText) throws JSONException {
        JSONObject root = new JSONObject(jsonText);
        int imported = 0;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            long now = System.currentTimeMillis();
            JSONArray chArr = root.optJSONArray("channels");
            if (chArr != null) {
                for (int i = 0; i < chArr.length(); i++) {
                    JSONObject o = chArr.optJSONObject(i);
                    if (o == null) continue;
                    String key = o.optString("key");
                    String cat = o.optString("category");
                    if (key.isEmpty() || cat.isEmpty()) continue;
                    ContentValues cv = new ContentValues();
                    cv.put("channel_key", key);
                    cv.put("channel_id", o.optString("id"));
                    cv.put("channel_name", o.optString("name"));
                    cv.put("category", cat);
                    cv.put("updated_ms", now);
                    db.insertWithOnConflict("channel_categories", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                    imported++;
                }
            }
            JSONArray vArr = root.optJSONArray("videos");
            if (vArr != null) {
                for (int i = 0; i < vArr.length(); i++) {
                    JSONObject o = vArr.optJSONObject(i);
                    if (o == null) continue;
                    String videoId = o.optString("videoId");
                    String cat = o.optString("category");
                    String tags = o.optString("tags");
                    if (videoId.isEmpty() || (cat.isEmpty() && tags.isEmpty())) continue;
                    ContentValues cv = new ContentValues();
                    cv.put("video_id", videoId);
                    cv.put("custom_category", cat);
                    cv.put("custom_tags", tags);
                    cv.put("updated_ms", now);
                    db.insertWithOnConflict("video_overrides", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                    imported++;
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return imported;
    }

    private PlaylistMeta loadMeta(SQLiteDatabase db, String playlistId) {
        try (Cursor c = db.rawQuery("SELECT title, total_count, last_synced_ms FROM playlists WHERE playlist_id=?",
                new String[]{playlistId})) {
            if (c.moveToFirst()) {
                return new PlaylistMeta(playlistId, safeStr(c.getString(0)), c.getInt(1), c.getLong(2));
            }
        }
        return new PlaylistMeta(playlistId, "", 0, 0L);
    }

    private Map<String, String> loadChannelCategoryMap(SQLiteDatabase db) {
        Map<String, String> map = new HashMap<>();
        try (Cursor c = db.rawQuery("SELECT channel_key, category FROM channel_categories", null)) {
            while (c.moveToNext()) {
                map.put(safeStr(c.getString(0)), safeStr(c.getString(1)));
            }
        }
        return map;
    }

    private Map<String, VideoOverride> loadVideoOverridesMap(SQLiteDatabase db) {
        Map<String, VideoOverride> map = new HashMap<>();
        try (Cursor c = db.rawQuery("SELECT video_id, custom_category, custom_tags FROM video_overrides", null)) {
            while (c.moveToNext()) {
                String vid = safeStr(c.getString(0));
                String cat = safeStr(c.getString(1));
                List<String> tags = parseCustomTags(safeStr(c.getString(2)));
                map.put(vid, new VideoOverride(cat, tags));
            }
        }
        return map;
    }

    private static Map<String, Integer> sortCategoryCounts(Map<String, Integer> raw) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(raw.entrySet());
        entries.sort((a, b) -> {
            if (PlaylistCategorizer.CATEGORY_ALL.equals(a.getKey())) return -1;
            if (PlaylistCategorizer.CATEGORY_ALL.equals(b.getKey())) return 1;
            if (PlaylistCategorizer.CATEGORY_OTHER.equals(a.getKey())) return 1;
            if (PlaylistCategorizer.CATEGORY_OTHER.equals(b.getKey())) return -1;
            int cmp = Integer.compare(b.getValue(), a.getValue());
            return cmp != 0 ? cmp : a.getKey().compareToIgnoreCase(b.getKey());
        });
        Map<String, Integer> sorted = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : entries) {
            sorted.put(e.getKey(), e.getValue());
        }
        return sorted;
    }

    private static String topVote(Map<String, Integer> votes) {
        String best = PlaylistCategorizer.CATEGORY_OTHER;
        int max = 0;
        for (Map.Entry<String, Integer> e : votes.entrySet()) {
            if (e.getValue() > max) {
                max = e.getValue();
                best = e.getKey();
            }
        }
        return best;
    }

    private static String[] parseSearchTerms(String query) {
        if (query == null) return new String[0];
        String trimmed = query.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) return new String[0];
        return trimmed.split("\\s+");
    }

    private static boolean matchesAllTerms(String lowerText, String[] terms) {
        String noSpaces = null;
        List<String> words = null;
        for (String term : terms) {
            if (lowerText.contains(term)) {
                continue;
            }
            if (noSpaces == null) {
                noSpaces = stripSpacesAndPunctuation(lowerText);
            }
            String cleanTerm = stripSpacesAndPunctuation(term);
            if (!cleanTerm.isEmpty() && noSpaces.contains(cleanTerm)) {
                continue;
            }
            if (cleanTerm.length() >= 3) {
                if (words == null) {
                    words = PlaylistCategorizer.tokenizeAscii(lowerText);
                }
                int maxDist = cleanTerm.length() >= 6 ? 2 : 1;
                boolean fuzzyHit = false;
                for (int i = 0, n = words.size(); i < n; i++) {
                    String w = words.get(i);
                    if (w.startsWith(cleanTerm) || boundedEditDistance(cleanTerm, w, maxDist) <= maxDist) {
                        fuzzyHit = true;
                        break;
                    }
                }
                if (fuzzyHit) {
                    continue;
                }
            }
            return false;
        }
        return true;
    }

    private static String stripSpacesAndPunctuation(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0, len = s.length(); i < len; i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static int boundedEditDistance(String a, String b, int maxDist) {
        int la = a.length();
        int lb = b.length();
        if (Math.abs(la - lb) > maxDist) {
            return maxDist + 1;
        }
        int[] prev = new int[lb + 1];
        int[] curr = new int[lb + 1];
        for (int j = 0; j <= lb; j++) prev[j] = j;
        for (int i = 1; i <= la; i++) {
            curr[0] = i;
            int rowMin = curr[0];
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= lb; j++) {
                int cost = (ca == b.charAt(j - 1)) ? 0 : 1;
                int v = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                curr[j] = v;
                if (v < rowMin) rowMin = v;
            }
            if (rowMin > maxDist) {
                return maxDist + 1;
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[lb];
    }

    public static List<String> parseCustomTags(@Nullable String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        String[] parts = raw.split(",");
        List<String> out = new ArrayList<>(parts.length);
        Set<String> seen = new LinkedHashSet<>();
        for (String p : parts) {
            String t = p.trim();
            if (!t.isEmpty() && seen.add(t.toLowerCase(Locale.ROOT))) {
                out.add(t);
            }
        }
        return out;
    }

    public static String joinUniqueTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) return "";
        Set<String> seen = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (String tag : tags) {
            if (tag == null) continue;
            String clean = tag.replace(',', ' ').trim();
            if (clean.isEmpty()) continue;
            if (seen.add(clean.toLowerCase(Locale.ROOT))) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(clean);
            }
        }
        return sb.toString();
    }

    private static String safeStr(@Nullable String s) {
        return s == null ? "" : s;
    }

    private static final class RawRow {
        final String videoId;
        final int position;
        final String title;
        final String channelId;
        final String channelName;
        final String channelKey;
        final String thumbnailUrl;
        final String lengthText;
        final long lengthSeconds;
        final String videoInfo;
        final String autoCategory;
        final String setVideoId;
        final boolean isUnavailable;

        RawRow(String videoId, int position, String title, String channelId, String channelName,
               String channelKey, String thumbnailUrl, String lengthText, long lengthSeconds,
               String videoInfo, String autoCategory, String setVideoId, boolean isUnavailable) {
            this.videoId = videoId;
            this.position = position;
            this.title = title;
            this.channelId = channelId;
            this.channelName = channelName;
            this.channelKey = channelKey;
            this.thumbnailUrl = thumbnailUrl;
            this.lengthText = lengthText;
            this.lengthSeconds = lengthSeconds;
            this.videoInfo = videoInfo;
            this.autoCategory = autoCategory;
            this.setVideoId = setVideoId;
            this.isUnavailable = isUnavailable;
        }
    }

    private static final class VideoOverride {
        final String category;
        final List<String> tags;

        VideoOverride(String category, List<String> tags) {
            this.category = category;
            this.tags = tags;
        }
    }

    private static final class ChannelAcc {
        final String channelKey;
        final String channelId;
        final String channelName;
        @Nullable final String manualCategory;
        int count;
        final Map<String, Integer> catVotes = new HashMap<>();

        ChannelAcc(String channelKey, String channelId, String channelName, @Nullable String manualCategory) {
            this.channelKey = channelKey;
            this.channelId = channelId;
            this.channelName = channelName;
            this.manualCategory = manualCategory;
        }
    }

    private static boolean isUnavailablePlaceholder(@Nullable String title) {
        if (title == null || title.isEmpty()) return true;
        String lower = title.trim().toLowerCase(Locale.ROOT);
        return lower.equals("[deleted video]")
                || lower.equals("[private video]")
                || lower.equals("deleted video")
                || lower.equals("private video")
                || lower.equals("unavailable video")
                || lower.equals("[unavailable video]");
    }

    private static String nonEmptyOr(@Nullable String preferred, String fallback) {
        return preferred != null && !preferred.isEmpty() ? preferred : fallback;
    }
}
