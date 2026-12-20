/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.downloads;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.downloads.DownloadForegroundService;
import app.morphe.extension.shared.downloads.DownloadManagerLauncher;
import app.morphe.extension.shared.downloads.DownloadProgressMath;
import app.morphe.extension.shared.downloads.DownloadRepository;
import app.morphe.extension.shared.downloads.DownloadStatus;
import app.morphe.extension.shared.downloads.DownloadTask;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;

/**
 * In-app Download Manager bottom sheet displaying queued, active, paused, failed,
 * and completed downloads with live speed/ETA metrics and Pause/Resume/Cancel/Retry/Play controls.
 */
@SuppressWarnings("unused")
public final class DownloadManagerSheet implements DownloadRepository.Listener {

    private static final int DIALOG_ANIM_MS = 220;
    private static final int NOTIFICATION_PERMISSION_REQ_CODE = 49103;
    private static volatile boolean notificationPermissionPrompted;
    private static volatile boolean launcherLifecycleRegistered;

    private static WeakReference<DownloadManagerSheet> activeSheetRef = new WeakReference<>(null);

    /**
     * Registers {@link DownloadManagerLauncher} and lifecycle resume listener so tapping
     * download notifications opens this sheet reliably.
     */
    public static void registerAndHandleIntent(@Nullable Activity activity) {
        DownloadManagerLauncher.setOpenManagerHandler(DownloadManagerSheet::show);
        if (activity != null && !launcherLifecycleRegistered) {
            Application app = activity.getApplication();
            if (app != null) {
                launcherLifecycleRegistered = true;
                app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityResumed(@NonNull Activity resumed) {
                        DownloadManagerLauncher.consumeIntent(resumed);
                    }

                    @Override public void onActivityCreated(@NonNull Activity a, @Nullable Bundle b) {}
                    @Override public void onActivityStarted(@NonNull Activity a) {}
                    @Override public void onActivityPaused(@NonNull Activity a) {}
                    @Override public void onActivityStopped(@NonNull Activity a) {}
                    @Override public void onActivitySaveInstanceState(@NonNull Activity a, @Nullable Bundle b) {}
                    @Override public void onActivityDestroyed(@NonNull Activity a) {}
                });
            }
        }
        DownloadManagerLauncher.consumeIntent(activity);
    }

    /**
     * Unwraps nested {@link ContextWrapper} instances to find a live, non-finishing {@link Activity}.
     */
    @Nullable
    public static Activity findLiveActivity(@Nullable Context context) {
        Context current = context != null ? context : Utils.getActivity();
        int depth = 0;
        while (current instanceof ContextWrapper wrapper && !(current instanceof Activity) && depth++ < 16) {
            current = wrapper.getBaseContext();
        }
        if (current instanceof Activity activity && !activity.isFinishing() && !activity.isDestroyed()) {
            return activity;
        }
        Activity fallback = Utils.getActivity();
        if (fallback != null && !fallback.isFinishing() && !fallback.isDestroyed()) {
            return fallback;
        }
        return null;
    }

    /**
     * Requests runtime notification permission once on Android 13+ so background progress stays visible.
     */
    public static void ensureNotificationPermission(@Nullable Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || notificationPermissionPrompted) {
            return;
        }
        notificationPermissionPrompted = true;
        try {
            if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        NOTIFICATION_PERMISSION_REQ_CODE);
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not request notification permission: " + ex.getMessage());
        }
    }

    public static void show(@Nullable Context context) {
        Activity activity = findLiveActivity(context);
        if (activity == null) {
            Utils.showToastShort("Open YouTube main screen to view downloads");
            return;
        }
        Utils.runOnMainThreadNowOrLater(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            try {
                DownloadManagerSheet previous = activeSheetRef.get();
                if (previous != null) {
                    previous.dismiss();
                }
                DownloadManagerSheet sheet = new DownloadManagerSheet(activity);
                activeSheetRef = new WeakReference<>(sheet);
                sheet.open();
            } catch (Exception ex) {
                Logger.printException(() -> "DownloadManagerSheet show failure", ex);
            }
        });
    }

    private final Activity activity;
    private final DownloadRepository repository;
    private final SheetBottomDialog.SlideDialog dialog;
    private final TextView subtitleView;
    private final TextView clearBtn;
    private final TextView emptyView;
    private final ListView listView;
    private final TasksAdapter adapter;
    private final LruCache<String, Bitmap> thumbnailCache = new LruCache<>(64);
    private final Set<String> loadingThumbnails = Collections.synchronizedSet(new HashSet<>());
    private List<DownloadTask> tasks = Collections.emptyList();

    private DownloadManagerSheet(Activity activity) {
        this.activity = activity;
        this.repository = DownloadRepository.getInstance(activity);

        SheetBottomDialog.DraggableLinearLayout mainLayout = SheetBottomDialog.createMainLayout(activity, null);
        mainLayout.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp12);

        // Top drag handle pill.
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(Dim.dp(3));
        handleBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 64));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Dim.dp8;
        mainLayout.addView(handle, handleLp);

        // Header row.
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(activity);
        titleView.setText("Downloads");
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(ThemeUtils.getDialogTitleColor());
        titleCol.addView(titleView);

        subtitleView = new TextView(activity);
        subtitleView.setTextSize(12);
        subtitleView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
        titleCol.addView(subtitleView);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clearBtn = createActionPill(activity, "Clear done", false);
        clearBtn.setOnClickListener(v -> repository.clearCompleted());
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearLp.rightMargin = Dim.dp(6);
        headerRow.addView(clearBtn, clearLp);

        TextView closeBtn = createActionPill(activity, "\u2715", false);
        headerRow.addView(closeBtn);
        mainLayout.addView(headerRow);

        emptyView = new TextView(activity);
        emptyView.setText("No downloads yet. Tap Download on any video to start.");
        emptyView.setTextSize(14);
        emptyView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 175));
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(Dim.dp16, Dim.dp(32), Dim.dp16, Dim.dp(32));
        mainLayout.addView(emptyView);

        listView = new ListView(activity);
        listView.setDivider(null);
        listView.setDividerHeight(Dim.dp(8));
        listView.setPadding(0, Dim.dp8, 0, 0);
        listView.setClipToPadding(false);
        adapter = new TasksAdapter();
        listView.setAdapter(adapter);
        mainLayout.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(58)));

        dialog = SheetBottomDialog.createSlideDialog(activity, mainLayout, DIALOG_ANIM_MS);
        dialog.setOwnerActivity(activity);
        closeBtn.setOnClickListener(v -> dismiss());

        Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityDestroyed(@NonNull Activity destroyed) {
                if (destroyed == activity) {
                    dismiss();
                }
            }

            @Override public void onActivityCreated(@NonNull Activity a, @Nullable Bundle b) {}
            @Override public void onActivityStarted(@NonNull Activity a) {}
            @Override public void onActivityResumed(@NonNull Activity a) {}
            @Override public void onActivityPaused(@NonNull Activity a) {}
            @Override public void onActivityStopped(@NonNull Activity a) {}
            @Override public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle b) {}
        };
        Application app = activity.getApplication();
        dialog.setOnDismissListener(d -> {
            repository.removeListener(DownloadManagerSheet.this);
            if (app != null) {
                app.unregisterActivityLifecycleCallbacks(lifecycle);
            }
        });
        if (app != null) {
            app.registerActivityLifecycleCallbacks(lifecycle);
        }
    }

    private void open() {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        repository.addListener(this);
        onDownloadsChanged(repository.getTasks());
        dialog.show();
    }

    private void dismiss() {
        try {
            repository.removeListener(this);
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDownloadsChanged(List<DownloadTask> updatedTasks) {
        this.tasks = updatedTasks != null ? updatedTasks : Collections.emptyList();
        int activeCount = 0;
        int doneCount = 0;
        for (DownloadTask task : this.tasks) {
            if (task.status.isActive()) activeCount++;
            if (task.status.isTerminal()) doneCount++;
        }
        subtitleView.setText(activeCount > 0
                ? activeCount + " active • " + this.tasks.size() + " total"
                : this.tasks.size() + " download" + (this.tasks.size() == 1 ? "" : "s"));
        clearBtn.setVisibility(doneCount > 0 ? View.VISIBLE : View.GONE);

        boolean isEmpty = this.tasks.isEmpty();
        emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        listView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }

    private void openCompletedFile(DownloadTask task) {
        if (task.outputUriString == null || task.outputUriString.isEmpty()) {
            Utils.showToastShort("File location unavailable");
            return;
        }
        try {
            Uri uri = Uri.parse(task.outputUriString);
            Intent viewIntent;
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                // Direct file:// URIs throw FileUriExposedException on Android 7+.
                viewIntent = new Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            } else {
                viewIntent = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, task.mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            activity.startActivity(viewIntent);
        } catch (ActivityNotFoundException ex) {
            Utils.showToastShort("No media player app found for " + task.mimeType);
        } catch (Exception ex) {
            Utils.showToastShort("Could not open downloaded file");
        }
    }

    private void loadThumbnailInto(ImageView view, String url) {
        view.setTag(url);
        Bitmap cached = thumbnailCache.get(url);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageBitmap(null);
        if (!loadingThumbnails.add(url)) {
            return;
        }
        Utils.runOnBackgroundThread(() -> {
            Bitmap bmp = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(8_000);
                conn.setReadTimeout(8_000);
                if (conn.getResponseCode() == 200) {
                    try (InputStream in = conn.getInputStream()) {
                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inPreferredConfig = Bitmap.Config.RGB_565;
                        bmp = BitmapFactory.decodeStream(in, null, opts);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
                loadingThumbnails.remove(url);
            }
            if (bmp != null) {
                thumbnailCache.put(url, bmp);
                Bitmap finalBmp = bmp;
                Utils.runOnMainThreadNowOrLater(() -> {
                    if (url.equals(view.getTag())) {
                        view.setImageBitmap(finalBmp);
                    }
                });
            }
        });
    }

    private final class TasksAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return tasks.size();
        }

        @Override
        public DownloadTask getItem(int position) {
            return tasks.get(position);
        }

        @Override
        public long getItemId(int position) {
            return tasks.get(position).id.hashCode();
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder;
            if (convertView == null) {
                holder = createRowView();
                convertView = holder.root;
                convertView.setTag(holder);
            } else {
                holder = (RowHolder) convertView.getTag();
            }
            bindRow(holder, getItem(position));
            return convertView;
        }

        private RowHolder createRowView() {
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(Dim.dp10, Dim.dp10, Dim.dp10, Dim.dp10);
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setCornerRadius(Dim.dp(12));
            cardBg.setColor(ThemeUtils.getCancelOrNeutralButtonBackgroundColor());
            card.setBackground(cardBg);

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.TOP);

            ImageView thumb = new ImageView(activity);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable thumbBg = new GradientDrawable();
            thumbBg.setCornerRadius(Dim.dp(8));
            thumbBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 24));
            thumb.setBackground(thumbBg);
            thumb.setClipToOutline(true);
            LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(Dim.dp(104), Dim.dp(58));
            thumbLp.rightMargin = Dim.dp10;
            top.addView(thumb, thumbLp);

            LinearLayout metaCol = new LinearLayout(activity);
            metaCol.setOrientation(LinearLayout.VERTICAL);

            TextView title = new TextView(activity);
            title.setTextSize(14);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(ThemeUtils.getDialogTitleColor());
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            metaCol.addView(title);

            TextView meta = new TextView(activity);
            meta.setTextSize(12);
            meta.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setPadding(0, Dim.dp(2), 0, Dim.dp(4));
            metaCol.addView(meta);

            TextView statusLine = new TextView(activity);
            statusLine.setTextSize(12);
            statusLine.setTextColor(ThemeUtils.getDialogTextColor());
            statusLine.setMaxLines(2);
            statusLine.setEllipsize(TextUtils.TruncateAt.END);
            metaCol.addView(statusLine);

            top.addView(metaCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(top);

            ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Dim.dp(6));
            barLp.topMargin = Dim.dp8;
            barLp.bottomMargin = Dim.dp(6);
            card.addView(bar, barLp);

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.END);
            TextView primaryBtn = createActionPill(activity, "", true);
            LinearLayout.LayoutParams primaryLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            primaryLp.rightMargin = Dim.dp(8);
            actions.addView(primaryBtn, primaryLp);

            TextView secondaryBtn = createActionPill(activity, "", false);
            actions.addView(secondaryBtn);
            card.addView(actions);

            return new RowHolder(card, thumb, title, meta, statusLine, bar, primaryBtn, secondaryBtn);
        }

        private void bindRow(RowHolder h, DownloadTask task) {
            h.title.setText(task.title);
            String channelPart = task.channel.isEmpty() ? "" : task.channel + " • ";
            String clipBadge = task.getClipBadge();
            String clipPart = clipBadge.isEmpty() ? "" : " • " + clipBadge;
            h.meta.setText(channelPart + task.qualityLabel + clipPart);

            String thumbUrl = task.thumbnailUrl != null && !task.thumbnailUrl.isEmpty()
                    ? task.thumbnailUrl
                    : "https://i.ytimg.com/vi/" + task.videoId + "/hqdefault.jpg";
            loadThumbnailInto(h.thumb, thumbUrl);

            int pct = task.getProgressPercent();
            long total = task.getTotalBytes();
            long rem = task.getRemainingBytes();

            switch (task.status) {
                case QUEUED -> {
                    h.statusLine.setText(total > 0
                            ? "Queued • " + DownloadProgressMath.formatBytes(total)
                            : "Queued");
                    h.progressBar.setVisibility(View.VISIBLE);
                    h.progressBar.setIndeterminate(true);
                    h.primaryBtn.setVisibility(View.VISIBLE);
                    h.primaryBtn.setText("Pause");
                    h.primaryBtn.setOnClickListener(v -> DownloadForegroundService.pauseTask(activity, task.id));
                    h.secondaryBtn.setVisibility(View.VISIBLE);
                    h.secondaryBtn.setText("Cancel");
                    h.secondaryBtn.setOnClickListener(v -> DownloadForegroundService.cancelTask(activity, task.id));
                }
                case DOWNLOADING -> {
                    StringBuilder sb = new StringBuilder();
                    sb.append(total > 0 ? pct + "%" : DownloadProgressMath.formatBytes(task.getDownloadedBytes()));
                    if (task.speedBytesPerSec > 0.0) {
                        sb.append(" • ").append(DownloadProgressMath.formatSpeed(task.speedBytesPerSec));
                    }
                    if (rem > 0L) {
                        sb.append(" • ").append(DownloadProgressMath.formatBytes(rem)).append(" left");
                        long eta = DownloadProgressMath.computeEtaSeconds(rem, task.speedBytesPerSec);
                        String etaStr = DownloadProgressMath.formatEta(eta);
                        if (!etaStr.isEmpty()) {
                            sb.append(" (~").append(etaStr).append(")");
                        }
                    }
                    h.statusLine.setText(sb.toString());
                    h.progressBar.setVisibility(View.VISIBLE);
                    h.progressBar.setIndeterminate(total <= 0L);
                    h.progressBar.setProgress(pct);
                    h.primaryBtn.setVisibility(View.VISIBLE);
                    h.primaryBtn.setText("Pause");
                    h.primaryBtn.setOnClickListener(v -> DownloadForegroundService.pauseTask(activity, task.id));
                    h.secondaryBtn.setVisibility(View.VISIBLE);
                    h.secondaryBtn.setText("Cancel");
                    h.secondaryBtn.setOnClickListener(v -> DownloadForegroundService.cancelTask(activity, task.id));
                }
                case PAUSED -> {
                    String remStr = rem > 0L ? " (" + DownloadProgressMath.formatBytes(rem) + " left)" : "";
                    h.statusLine.setText("Paused • " + pct + "%" + remStr);
                    h.progressBar.setVisibility(View.VISIBLE);
                    h.progressBar.setIndeterminate(false);
                    h.progressBar.setProgress(pct);
                    h.primaryBtn.setVisibility(View.VISIBLE);
                    h.primaryBtn.setText("Resume");
                    h.primaryBtn.setOnClickListener(v -> DownloadForegroundService.resumeTask(activity, task.id));
                    h.secondaryBtn.setVisibility(View.VISIBLE);
                    h.secondaryBtn.setText("Cancel");
                    h.secondaryBtn.setOnClickListener(v -> DownloadForegroundService.cancelTask(activity, task.id));
                }
                case MUXING -> {
                    h.statusLine.setText("Finalizing media file...");
                    h.progressBar.setVisibility(View.VISIBLE);
                    h.progressBar.setIndeterminate(true);
                    h.primaryBtn.setVisibility(View.GONE);
                    h.secondaryBtn.setVisibility(View.GONE);
                }
                case FAILED -> {
                    String err = task.errorMessage != null && !task.errorMessage.isEmpty()
                            ? task.errorMessage : "Unknown error";
                    h.statusLine.setText("Failed • " + err);
                    h.progressBar.setVisibility(View.GONE);
                    h.primaryBtn.setVisibility(View.VISIBLE);
                    h.primaryBtn.setText("Retry");
                    h.primaryBtn.setOnClickListener(v -> DownloadForegroundService.retryTask(activity, task.id));
                    h.secondaryBtn.setVisibility(View.VISIBLE);
                    h.secondaryBtn.setText("Remove");
                    h.secondaryBtn.setOnClickListener(v -> DownloadForegroundService.cancelTask(activity, task.id));
                }
                case COMPLETED, CANCELED -> {
                    String loc = task.outputLocation != null && !task.outputLocation.isEmpty()
                            ? " • " + task.outputLocation : "";
                    h.statusLine.setText("Completed • " + DownloadProgressMath.formatBytes(total) + loc);
                    h.progressBar.setVisibility(View.GONE);
                    h.primaryBtn.setVisibility(View.VISIBLE);
                    h.primaryBtn.setText("Play");
                    h.primaryBtn.setOnClickListener(v -> openCompletedFile(task));
                    h.secondaryBtn.setVisibility(View.VISIBLE);
                    h.secondaryBtn.setText("Remove");
                    h.secondaryBtn.setOnClickListener(v -> DownloadForegroundService.cancelTask(activity, task.id));
                }
            }
        }
    }

    private record RowHolder(
            LinearLayout root,
            ImageView thumb,
            TextView title,
            TextView meta,
            TextView statusLine,
            ProgressBar progressBar,
            TextView primaryBtn,
            TextView secondaryBtn
    ) {}

    static TextView createActionPill(Context context, String label, boolean emphasized) {
        TextView btn = new TextView(context);
        btn.setText(label);
        btn.setTextSize(12);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextColor(ThemeUtils.getAppForegroundColor());
        btn.setPadding(Dim.dp12, Dim.dp(6), Dim.dp12, Dim.dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dim.dp(16));
        bg.setColor(emphasized
                ? ThemeUtils.getOkButtonBackgroundColor()
                : ThemeUtils.getDialogBackgroundColor());
        btn.setBackground(bg);
        return btn;
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
