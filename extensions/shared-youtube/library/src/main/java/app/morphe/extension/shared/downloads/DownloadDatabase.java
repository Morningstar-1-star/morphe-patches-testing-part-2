/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Persistent SQLite store for background in-app downloads so queue state, byte progress,
 * and completed exports survive app minimization and process restarts.
 */
public final class DownloadDatabase extends SQLiteOpenHelper {

    private static final String DB_NAME = "morphe_in_app_downloads.db";
    private static final int DB_VERSION = 2;
    private static final String TABLE = "downloads";

    private static final String COL_ID = "id";
    private static final String COL_VIDEO_ID = "video_id";
    private static final String COL_TITLE = "title";
    private static final String COL_CHANNEL = "channel";
    private static final String COL_THUMBNAIL_URL = "thumbnail_url";
    private static final String COL_QUALITY_LABEL = "quality_label";
    private static final String COL_IS_AUDIO_ONLY = "is_audio_only";
    private static final String COL_IS_WEBM = "is_webm";
    private static final String COL_VIDEO_ITAG = "video_itag";
    private static final String COL_AUDIO_ITAG = "audio_itag";
    private static final String COL_EXTENSION = "extension";
    private static final String COL_MIME_TYPE = "mime_type";
    private static final String COL_STATUS = "status";
    private static final String COL_VIDEO_DOWN = "video_downloaded_bytes";
    private static final String COL_VIDEO_TOT = "video_total_bytes";
    private static final String COL_AUDIO_DOWN = "audio_downloaded_bytes";
    private static final String COL_AUDIO_TOT = "audio_total_bytes";
    private static final String COL_PART_VIDEO = "part_video_path";
    private static final String COL_PART_AUDIO = "part_audio_path";
    private static final String COL_OUTPUT_URI = "output_uri";
    private static final String COL_OUTPUT_LOC = "output_location";
    private static final String COL_ERROR = "error_message";
    private static final String COL_CLIP_START_MS = "clip_start_ms";
    private static final String COL_CLIP_END_MS = "clip_end_ms";
    private static final String COL_CREATED_AT = "created_at_ms";
    private static final String COL_UPDATED_AT = "updated_at_ms";

    public DownloadDatabase(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                + COL_ID + " TEXT PRIMARY KEY,"
                + COL_VIDEO_ID + " TEXT NOT NULL,"
                + COL_TITLE + " TEXT NOT NULL,"
                + COL_CHANNEL + " TEXT NOT NULL,"
                + COL_THUMBNAIL_URL + " TEXT,"
                + COL_QUALITY_LABEL + " TEXT NOT NULL,"
                + COL_IS_AUDIO_ONLY + " INTEGER NOT NULL,"
                + COL_IS_WEBM + " INTEGER NOT NULL,"
                + COL_VIDEO_ITAG + " INTEGER NOT NULL,"
                + COL_AUDIO_ITAG + " INTEGER NOT NULL,"
                + COL_EXTENSION + " TEXT NOT NULL,"
                + COL_MIME_TYPE + " TEXT NOT NULL,"
                + COL_STATUS + " TEXT NOT NULL,"
                + COL_VIDEO_DOWN + " INTEGER NOT NULL,"
                + COL_VIDEO_TOT + " INTEGER NOT NULL,"
                + COL_AUDIO_DOWN + " INTEGER NOT NULL,"
                + COL_AUDIO_TOT + " INTEGER NOT NULL,"
                + COL_PART_VIDEO + " TEXT,"
                + COL_PART_AUDIO + " TEXT,"
                + COL_OUTPUT_URI + " TEXT,"
                + COL_OUTPUT_LOC + " TEXT,"
                + COL_ERROR + " TEXT,"
                + COL_CLIP_START_MS + " INTEGER NOT NULL DEFAULT -1,"
                + COL_CLIP_END_MS + " INTEGER NOT NULL DEFAULT -1,"
                + COL_CREATED_AT + " INTEGER NOT NULL,"
                + COL_UPDATED_AT + " INTEGER NOT NULL"
                + ")");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_status_created ON "
                + TABLE + " (" + COL_STATUS + ", " + COL_CREATED_AT + " DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE " + TABLE + " ADD COLUMN " + COL_CLIP_START_MS + " INTEGER NOT NULL DEFAULT -1");
            } catch (Exception ignored) {
            }
            try {
                db.execSQL("ALTER TABLE " + TABLE + " ADD COLUMN " + COL_CLIP_END_MS + " INTEGER NOT NULL DEFAULT -1");
            } catch (Exception ignored) {
            }
        }
    }

    public synchronized void upsertTask(DownloadTask task) {
        ContentValues values = new ContentValues();
        values.put(COL_ID, task.id);
        values.put(COL_VIDEO_ID, task.videoId);
        values.put(COL_TITLE, task.title);
        values.put(COL_CHANNEL, task.channel);
        values.put(COL_THUMBNAIL_URL, task.thumbnailUrl);
        values.put(COL_QUALITY_LABEL, task.qualityLabel);
        values.put(COL_IS_AUDIO_ONLY, task.isAudioOnly ? 1 : 0);
        values.put(COL_IS_WEBM, task.isWebm ? 1 : 0);
        values.put(COL_VIDEO_ITAG, task.videoItag);
        values.put(COL_AUDIO_ITAG, task.audioItag);
        values.put(COL_EXTENSION, task.extension);
        values.put(COL_MIME_TYPE, task.mimeType);
        values.put(COL_STATUS, task.status.name());
        values.put(COL_VIDEO_DOWN, task.videoDownloadedBytes);
        values.put(COL_VIDEO_TOT, task.videoTotalBytes);
        values.put(COL_AUDIO_DOWN, task.audioDownloadedBytes);
        values.put(COL_AUDIO_TOT, task.audioTotalBytes);
        values.put(COL_PART_VIDEO, task.partVideoPath);
        values.put(COL_PART_AUDIO, task.partAudioPath);
        values.put(COL_OUTPUT_URI, task.outputUriString);
        values.put(COL_OUTPUT_LOC, task.outputLocation);
        values.put(COL_ERROR, task.errorMessage);
        values.put(COL_CLIP_START_MS, task.clipStartMs);
        values.put(COL_CLIP_END_MS, task.clipEndMs);
        values.put(COL_CREATED_AT, task.createdAtMs);
        values.put(COL_UPDATED_AT, task.updatedAtMs);
        getWritableDatabase().insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void updateProgress(String id, long videoDown, long videoTot,
                                            long audioDown, long audioTot, long nowMs) {
        ContentValues values = new ContentValues();
        values.put(COL_VIDEO_DOWN, Math.max(0L, videoDown));
        values.put(COL_VIDEO_TOT, Math.max(0L, videoTot));
        values.put(COL_AUDIO_DOWN, Math.max(0L, audioDown));
        values.put(COL_AUDIO_TOT, Math.max(0L, audioTot));
        values.put(COL_UPDATED_AT, nowMs);
        getWritableDatabase().update(TABLE, values, COL_ID + " = ?", new String[]{id});
    }

    public synchronized void deleteTask(String id) {
        getWritableDatabase().delete(TABLE, COL_ID + " = ?", new String[]{id});
    }

    public synchronized void deleteCompleted() {
        getWritableDatabase().delete(TABLE, COL_STATUS + " IN (?, ?)",
                new String[]{DownloadStatus.COMPLETED.name(), DownloadStatus.CANCELED.name()});
    }

    /**
     * Converts downloads interrupted in DOWNLOADING/MUXING state after process death back to QUEUED
     * so resuming/starting service picks up cleanly from saved {@code .part} byte offsets.
     */
    public synchronized int recoverInterruptedTasks(long nowMs) {
        ContentValues values = new ContentValues();
        values.put(COL_STATUS, DownloadStatus.QUEUED.name());
        values.put(COL_UPDATED_AT, nowMs);
        return getWritableDatabase().update(TABLE, values, COL_STATUS + " IN (?, ?)",
                new String[]{DownloadStatus.DOWNLOADING.name(), DownloadStatus.MUXING.name()});
    }

    @Nullable
    public synchronized DownloadTask getTask(String id) {
        try (Cursor cursor = getReadableDatabase().query(
                TABLE, null, COL_ID + " = ?", new String[]{id}, null, null, null)) {
            if (cursor.moveToFirst()) {
                return readRow(cursor);
            }
        }
        return null;
    }

    public synchronized List<DownloadTask> getAllTasks() {
        List<DownloadTask> result = new ArrayList<>();
        // Order active/queued first, then paused/failed, then newest completed.
        String orderBy = "CASE " + COL_STATUS
                + " WHEN 'DOWNLOADING' THEN 0"
                + " WHEN 'MUXING' THEN 1"
                + " WHEN 'QUEUED' THEN 2"
                + " WHEN 'PAUSED' THEN 3"
                + " WHEN 'FAILED' THEN 4"
                + " ELSE 5 END ASC, " + COL_CREATED_AT + " DESC";
        try (Cursor cursor = getReadableDatabase().query(
                TABLE, null, null, null, null, null, orderBy)) {
            while (cursor.moveToNext()) {
                result.add(readRow(cursor));
            }
        }
        return result;
    }

    @Nullable
    public synchronized DownloadTask getNextQueuedTask() {
        try (Cursor cursor = getReadableDatabase().query(
                TABLE, null, COL_STATUS + " = ?",
                new String[]{DownloadStatus.QUEUED.name()},
                null, null, COL_CREATED_AT + " ASC", "1")) {
            if (cursor.moveToFirst()) {
                return readRow(cursor);
            }
        }
        return null;
    }

    private static DownloadTask readRow(Cursor cursor) {
        String rawStatus = cursor.getString(cursor.getColumnIndexOrThrow(COL_STATUS));
        DownloadStatus status;
        try {
            status = DownloadStatus.valueOf(rawStatus);
        } catch (IllegalArgumentException ex) {
            status = DownloadStatus.FAILED;
        }
        int clipStartIdx = cursor.getColumnIndex(COL_CLIP_START_MS);
        int clipEndIdx = cursor.getColumnIndex(COL_CLIP_END_MS);
        long clipStart = clipStartIdx >= 0 ? cursor.getLong(clipStartIdx) : -1L;
        long clipEnd = clipEndIdx >= 0 ? cursor.getLong(clipEndIdx) : -1L;
        return new DownloadTask(
                cursor.getString(cursor.getColumnIndexOrThrow(COL_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_VIDEO_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_TITLE)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_CHANNEL)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_THUMBNAIL_URL)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_QUALITY_LABEL)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_IS_AUDIO_ONLY)) != 0,
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_IS_WEBM)) != 0,
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_VIDEO_ITAG)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_AUDIO_ITAG)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_EXTENSION)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MIME_TYPE)),
                status,
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_VIDEO_DOWN)),
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_VIDEO_TOT)),
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_AUDIO_DOWN)),
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_AUDIO_TOT)),
                0.0,
                cursor.getString(cursor.getColumnIndexOrThrow(COL_PART_VIDEO)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_PART_AUDIO)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_OUTPUT_URI)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_OUTPUT_LOC)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_ERROR)),
                clipStart,
                clipEnd,
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT)),
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT))
        );
    }
}
