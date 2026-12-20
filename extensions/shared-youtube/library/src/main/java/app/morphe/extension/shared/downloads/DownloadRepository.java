/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import android.content.Context;

import androidx.annotation.Nullable;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * Coordinates persistent download state in {@link DownloadDatabase}, in-memory live speeds,
 * listener notifications, and part-file paths.
 */
public final class DownloadRepository {

    public interface Listener {
        void onDownloadsChanged(List<DownloadTask> tasks);
    }

    @Nullable
    private static volatile DownloadRepository instance;

    private final Context appContext;
    private final DownloadDatabase db;
    private final File partsDir;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Double> liveSpeedsBps = new ConcurrentHashMap<>();
    private volatile long lastNotifyMs;

    private DownloadRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.db = new DownloadDatabase(this.appContext);
        this.partsDir = new File(this.appContext.getFilesDir(), "morphe_downloads");
        if (!partsDir.exists() && !partsDir.mkdirs()) {
            Logger.printInfo(() -> "Could not create downloads parts directory: " + partsDir);
        }
        int recovered = db.recoverInterruptedTasks(System.currentTimeMillis());
        if (recovered > 0) {
            Logger.printDebug(() -> "Recovered " + recovered + " interrupted download tasks");
        }
    }

    public static DownloadRepository getInstance(Context context) {
        DownloadRepository existing = instance;
        if (existing != null) {
            return existing;
        }
        synchronized (DownloadRepository.class) {
            if (instance == null) {
                instance = new DownloadRepository(context);
            }
            return instance;
        }
    }

    public void addListener(Listener listener) {
        listeners.addIfAbsent(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public List<DownloadTask> getTasks() {
        List<DownloadTask> rows = db.getAllTasks();
        for (int i = 0; i < rows.size(); i++) {
            DownloadTask row = rows.get(i);
            Double liveSpeed = liveSpeedsBps.get(row.id);
            if (row.status == DownloadStatus.DOWNLOADING && liveSpeed != null && liveSpeed > 0.0) {
                rows.set(i, row.withProgress(
                        row.videoDownloadedBytes, row.videoTotalBytes,
                        row.audioDownloadedBytes, row.audioTotalBytes,
                        liveSpeed, row.updatedAtMs));
            }
        }
        return rows;
    }

    @Nullable
    public DownloadTask getTask(String id) {
        return db.getTask(id);
    }

    @Nullable
    public DownloadTask getNextQueuedTask() {
        return db.getNextQueuedTask();
    }

    public DownloadTask enqueue(String videoId, String title, String channel,
                                @Nullable String thumbnailUrl, DownloadFormatOption option) {
        return enqueueClip(videoId, title, channel, thumbnailUrl, option, -1L, -1L, 0L);
    }

    public DownloadTask enqueueClip(String videoId, String title, String channel,
                                    @Nullable String thumbnailUrl, DownloadFormatOption option,
                                    long clipStartMs, long clipEndMs, long videoDurationMs) {
        long now = System.currentTimeMillis();
        String id = videoId + "_" + option.videoItag + "_" + option.audioItag + "_" + now;
        String videoPart = option.isAudioOnly
                ? null
                : new File(partsDir, id + "_video.part").getAbsolutePath();
        String audioPart = option.audioUrl != null
                ? new File(partsDir, id + "_audio.part").getAbsolutePath()
                : null;

        boolean hasClip = clipStartMs >= 0L && clipEndMs > clipStartMs;
        long videoEst = hasClip
                ? DownloadClipRange.estimateClipBytes(option.videoBytes, videoDurationMs, clipStartMs, clipEndMs)
                : option.videoBytes;
        long audioEst = hasClip
                ? DownloadClipRange.estimateClipBytes(option.audioBytes, videoDurationMs, clipStartMs, clipEndMs)
                : option.audioBytes;

        DownloadTask task = new DownloadTask(
                id,
                videoId,
                title == null || title.isBlank() ? videoId : title.trim(),
                channel == null ? "" : channel.trim(),
                thumbnailUrl,
                option.label,
                option.isAudioOnly,
                option.isWebm,
                option.videoItag,
                option.audioItag,
                option.extension,
                option.mimeType,
                DownloadStatus.QUEUED,
                0L,
                videoEst,
                0L,
                audioEst,
                0.0,
                videoPart,
                audioPart,
                null,
                null,
                null,
                hasClip ? clipStartMs : -1L,
                hasClip ? clipEndMs : -1L,
                now,
                now
        );
        db.upsertTask(task);
        notifyListenersNow();
        return task;
    }

    public void updateProgress(String id, long videoDown, long videoTot,
                               long audioDown, long audioTot, double speedBps, boolean forceNotify) {
        long now = System.currentTimeMillis();
        liveSpeedsBps.put(id, Math.max(0.0, speedBps));
        db.updateProgress(id, videoDown, videoTot, audioDown, audioTot, now);
        if (forceNotify || now - lastNotifyMs >= 300L) {
            lastNotifyMs = now;
            notifyListenersNow();
        }
    }

    public void transitionStatus(String id, DownloadStatus nextStatus, @Nullable String error) {
        DownloadTask current = db.getTask(id);
        if (current == null || !current.status.canTransitionTo(nextStatus)) {
            return;
        }
        if (nextStatus != DownloadStatus.DOWNLOADING) {
            liveSpeedsBps.remove(id);
        }
        db.upsertTask(current.withStatus(nextStatus, error, System.currentTimeMillis()));
        notifyListenersNow();
    }

    public void markCompleted(String id, String uriString, String location) {
        DownloadTask current = db.getTask(id);
        if (current == null) {
            return;
        }
        liveSpeedsBps.remove(id);
        cleanupParts(current);
        db.upsertTask(current.withCompleted(uriString, location, System.currentTimeMillis()));
        notifyListenersNow();
    }

    public void cancelAndDelete(String id) {
        DownloadTask current = db.getTask(id);
        liveSpeedsBps.remove(id);
        if (current != null) {
            cleanupParts(current);
        }
        db.deleteTask(id);
        notifyListenersNow();
    }

    public void clearCompleted() {
        db.deleteCompleted();
        notifyListenersNow();
    }

    private static void cleanupParts(DownloadTask task) {
        deleteQuietly(task.partVideoPath);
        deleteQuietly(task.partAudioPath);
        if (task.partVideoPath != null && !task.partVideoPath.isEmpty()) {
            deleteQuietly(task.partVideoPath + ".clip");
        }
        if (task.partAudioPath != null && !task.partAudioPath.isEmpty()) {
            deleteQuietly(task.partAudioPath + ".clip");
        }
    }

    private static void deleteQuietly(@Nullable String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        try {
            File file = new File(path);
            if (file.exists() && !file.delete()) {
                Logger.printDebug(() -> "Failed to delete part file: " + path);
            }
        } catch (Exception ignored) {
        }
    }

    public void notifyListenersNow() {
        if (listeners.isEmpty()) {
            return;
        }
        List<DownloadTask> snapshot = getTasks();
        Utils.runOnMainThreadNowOrLater(() -> {
            for (Listener listener : listeners) {
                try {
                    listener.onDownloadsChanged(snapshot);
                } catch (Exception ex) {
                    Logger.printException(() -> "Download listener failure", ex);
                }
            }
        });
    }
}
