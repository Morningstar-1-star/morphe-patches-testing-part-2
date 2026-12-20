/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import app.morphe.extension.shared.Logger;

/**
 * DataSync foreground service keeping in-app downloads alive when the app is minimized
 * or while another video is playing.
 */
public final class DownloadForegroundService extends Service {

    private static final String ACTION_START = "app.morphe.extension.shared.downloads.ACTION_START";
    private static final String ACTION_PAUSE = "app.morphe.extension.shared.downloads.ACTION_PAUSE";
    private static final String ACTION_CANCEL = "app.morphe.extension.shared.downloads.ACTION_CANCEL";
    private static final String EXTRA_TASK_ID = "task_id";

    private static final String CHANNEL_ID = "morphe_background_downloads";
    private static final int NOTIFICATION_ID = 49102;
    private static final int RESULT_NOTIFICATION_BASE_ID = 49200;

    private final ExecutorService workerExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "morphe-download-worker");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private final AtomicBoolean loopRunning = new AtomicBoolean(false);
    @Nullable
    private volatile String activeTaskId;
    private volatile long lastNotifyMs;
    private volatile int lastStartId;

    public static void startQueue(Context context) {
        Intent intent = new Intent(context.getApplicationContext(), DownloadForegroundService.class)
                .setAction(ACTION_START);
        try {
            context.getApplicationContext().startForegroundService(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not start DownloadForegroundService", ex);
        }
    }

    public static void pauseTask(Context context, String taskId) {
        InAppDownloadEngine.requestPause(taskId);
        DownloadRepository.getInstance(context).transitionStatus(taskId, DownloadStatus.PAUSED, null);
    }

    public static void resumeTask(Context context, String taskId) {
        InAppDownloadEngine.clearFlags(taskId);
        DownloadRepository.getInstance(context).transitionStatus(taskId, DownloadStatus.QUEUED, null);
        startQueue(context);
    }

    public static void retryTask(Context context, String taskId) {
        InAppDownloadEngine.clearFlags(taskId);
        DownloadRepository.getInstance(context).transitionStatus(taskId, DownloadStatus.QUEUED, null);
        startQueue(context);
    }

    public static void cancelTask(Context context, String taskId) {
        InAppDownloadEngine.requestCancel(taskId);
        DownloadRepository.getInstance(context).cancelAndDelete(taskId);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (!loopRunning.get()) {
            // Satisfy startForeground contract safely on Android 14/15 without clobbering active progress.
            if (!postForegroundNotification(buildIdleNotification())) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        }

        String action = intent != null ? intent.getAction() : ACTION_START;
        String targetId = intent != null ? intent.getStringExtra(EXTRA_TASK_ID) : null;

        if (ACTION_PAUSE.equals(action) && targetId != null) {
            pauseTask(this, targetId);
        } else if (ACTION_CANCEL.equals(action) && targetId != null) {
            cancelTask(this, targetId);
        }

        drainQueueAsync();
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        String current = activeTaskId;
        if (current != null) {
            InAppDownloadEngine.requestPause(current);
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf(startId);
    }

    @Override
    public void onDestroy() {
        String current = activeTaskId;
        if (current != null) {
            InAppDownloadEngine.requestPause(current);
        }
        workerExecutor.shutdownNow();
        super.onDestroy();
    }

    private void drainQueueAsync() {
        if (!loopRunning.compareAndSet(false, true)) {
            return;
        }
        workerExecutor.execute(() -> {
            try {
                DownloadRepository repo = DownloadRepository.getInstance(this);
                while (true) {
                    DownloadTask next = repo.getNextQueuedTask();
                    if (next == null) {
                        break;
                    }
                    activeTaskId = next.id;
                    postForegroundNotification(buildTaskNotification(next));
                    InAppDownloadEngine.executeTask(this, next, new InAppDownloadEngine.ServiceCallback() {
                        @Override
                        public void onTaskNotificationUpdate(DownloadTask updated) {
                            long now = System.currentTimeMillis();
                            if (now - lastNotifyMs >= 500L || updated.status == DownloadStatus.MUXING) {
                                lastNotifyMs = now;
                                notifyManager(buildTaskNotification(updated));
                            }
                        }

                        @Override
                        public void onTaskFinished(DownloadTask finished, boolean success,
                                                   @Nullable String errorMessage) {
                            postCompletionNotification(finished, success, errorMessage);
                        }
                    });
                    activeTaskId = null;
                }
            } finally {
                activeTaskId = null;
                final int stopId = lastStartId;
                DownloadRepository repo = DownloadRepository.getInstance(this);
                boolean hasMore = repo.getNextQueuedTask() != null;
                loopRunning.set(false);
                if (hasMore) {
                    drainQueueAsync();
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf(stopId);
                }
            }
        });
    }

    private void ensureChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Background downloads", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Progress and completion alerts for in-app video downloads");
            manager.createNotificationChannel(channel);
        }
    }

    private boolean postForegroundNotification(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "startForeground rejected", ex);
            return false;
        }
    }

    private void notifyManager(Notification notification) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            try {
                manager.notify(NOTIFICATION_ID, notification);
            } catch (Exception ignored) {
            }
        }
    }

    private Notification buildIdleNotification() {
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Preparing download...")
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(createOpenManagerIntent())
                .build();
    }

    private Notification buildTaskNotification(DownloadTask task) {
        int pct = task.getProgressPercent();
        boolean indeterminate = task.status == DownloadStatus.MUXING || task.getTotalBytes() <= 0L;
        String text;
        if (task.status == DownloadStatus.MUXING) {
            text = "Finalizing file...";
        } else {
            StringBuilder sb = new StringBuilder();
            if (task.getTotalBytes() > 0L) {
                sb.append(pct).append("%");
            } else {
                sb.append(DownloadProgressMath.formatBytes(task.getDownloadedBytes()));
            }
            if (task.speedBytesPerSec > 0.0) {
                sb.append(" • ").append(DownloadProgressMath.formatSpeed(task.speedBytesPerSec));
            }
            long rem = task.getRemainingBytes();
            if (rem > 0L) {
                sb.append(" • ").append(DownloadProgressMath.formatBytes(rem)).append(" left");
            }
            text = sb.toString();
        }

        Intent pauseIntent = new Intent(this, DownloadForegroundService.class)
                .setAction(ACTION_PAUSE)
                .putExtra(EXTRA_TASK_ID, task.id);
        PendingIntent pausePending = PendingIntent.getForegroundService(
                this, task.id.hashCode(), pauseIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent cancelIntent = new Intent(this, DownloadForegroundService.class)
                .setAction(ACTION_CANCEL)
                .putExtra(EXTRA_TASK_ID, task.id);
        PendingIntent cancelPending = PendingIntent.getForegroundService(
                this, task.id.hashCode() + 1, cancelIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(task.title)
                .setContentText(text)
                .setSubText(task.qualityLabel)
                .setProgress(100, pct, indeterminate)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(createOpenManagerIntent())
                .addAction(new Notification.Action.Builder(null, "Pause", pausePending).build())
                .addAction(new Notification.Action.Builder(null, "Cancel", cancelPending).build())
                .build();
    }

    private void postCompletionNotification(DownloadTask task, boolean success, @Nullable String error) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(success ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                .setContentTitle(task.title)
                .setContentText(success
                        ? "Saved (" + task.qualityLabel + ") to " + (task.outputLocation != null ? task.outputLocation : "Downloads")
                        : "Download failed: " + (error != null ? error : "Error"))
                .setAutoCancel(true);

        if (success && task.outputUriString != null && !task.outputUriString.isEmpty()) {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(task.outputUriString), task.mimeType)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            builder.setContentIntent(PendingIntent.getActivity(
                    this, task.id.hashCode() + 2, viewIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        } else {
            builder.setContentIntent(createOpenManagerIntent());
        }
        try {
            int notifyId = RESULT_NOTIFICATION_BASE_ID + Math.abs(task.id.hashCode() % 1000);
            manager.notify(notifyId, builder.build());
        } catch (Exception ignored) {
        }
    }

    @Nullable
    private PendingIntent createOpenManagerIntent() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch == null) {
            return null;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        launch.putExtra(DownloadManagerLauncher.EXTRA_OPEN_DOWNLOADS, true);
        return PendingIntent.getActivity(
                this, 901, launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
