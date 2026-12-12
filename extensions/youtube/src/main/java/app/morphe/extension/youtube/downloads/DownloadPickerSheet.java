/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.downloads;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.List;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.downloads.DownloadForegroundService;
import app.morphe.extension.shared.downloads.DownloadFormatOption;
import app.morphe.extension.shared.downloads.DownloadProgressMath;
import app.morphe.extension.shared.downloads.DownloadRepository;
import app.morphe.extension.shared.downloads.DownloadStreamResolver;
import app.morphe.extension.shared.downloads.DownloadTask;
import app.morphe.extension.shared.downloads.InAppDownloadEngine;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;

/**
 * Quality &amp; format selector sheet shown when tapping Download in {@code IN_APP} mode.
 * Resolves streams on a background thread and dispatches enqueued jobs to {@link DownloadForegroundService}.
 */
public final class DownloadPickerSheet {

    private static final int DIALOG_ANIM_MS = 220;

    private DownloadPickerSheet() {
    }

    public static void showForVideo(@Nullable Context context, String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            return;
        }
        Activity activity = DownloadManagerSheet.findLiveActivity(context);
        if (activity == null) {
            Utils.showToastShort("Could not open download options");
            return;
        }
        Utils.runOnMainThreadNowOrLater(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            openDialog(activity, videoId);
        });
    }

    private static void openDialog(Activity activity, String videoId) {
        DownloadRepository repo = DownloadRepository.getInstance(activity);
        int activeCount = 0;
        List<DownloadTask> existing = repo.getTasks();
        for (DownloadTask t : existing) {
            if (t.status.isActive()) activeCount++;
        }

        SheetBottomDialog.DraggableLinearLayout mainLayout = SheetBottomDialog.createMainLayout(activity, null);
        mainLayout.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp12);

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(Dim.dp(3));
        handleBg.setColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 64));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Dim.dp8;
        mainLayout.addView(handle, handleLp);

        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView headerTitle = new TextView(activity);
        headerTitle.setText("Download video");
        headerTitle.setTextSize(17);
        headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitle.setTextColor(ThemeUtils.getDialogTitleColor());
        headerRow.addView(headerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String queueText = activeCount > 0 ? "Queue (" + activeCount + ")" : "Downloads (" + existing.size() + ")";
        TextView queueBtn = DownloadManagerSheet.createActionPill(activity, queueText, activeCount > 0);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qLp.rightMargin = Dim.dp(6);
        headerRow.addView(queueBtn, qLp);

        TextView closeBtn = DownloadManagerSheet.createActionPill(activity, "\u2715", false);
        headerRow.addView(closeBtn);
        mainLayout.addView(headerRow);

        TextView videoTitleView = new TextView(activity);
        videoTitleView.setText("Resolving available formats...");
        videoTitleView.setTextSize(13);
        videoTitleView.setTextColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 200));
        videoTitleView.setMaxLines(2);
        videoTitleView.setEllipsize(TextUtils.TruncateAt.END);
        videoTitleView.setPadding(0, Dim.dp(6), 0, Dim.dp8);
        mainLayout.addView(videoTitleView);

        ProgressBar spinner = new ProgressBar(activity);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(Dim.dp(32), Dim.dp(32));
        spLp.gravity = Gravity.CENTER_HORIZONTAL;
        spLp.topMargin = Dim.dp12;
        spLp.bottomMargin = Dim.dp12;
        mainLayout.addView(spinner, spLp);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout optionsList = new LinearLayout(activity);
        optionsList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(optionsList);
        scroll.setVisibility(View.GONE);
        mainLayout.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(45)));

        SheetBottomDialog.SlideDialog dialog = SheetBottomDialog.createSlideDialog(activity, mainLayout, DIALOG_ANIM_MS);
        dialog.setOwnerActivity(activity);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        queueBtn.setOnClickListener(v -> {
            dialog.dismiss();
            DownloadManagerSheet.show(activity);
        });

        try {
            dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "DownloadPickerSheet show failure", ex);
            return;
        }

        fetchFormats(activity, videoId, repo, dialog, spinner, scroll, videoTitleView, optionsList);
    }

    private static void fetchFormats(
            Activity activity,
            String videoId,
            DownloadRepository repo,
            SheetBottomDialog.SlideDialog dialog,
            ProgressBar spinner,
            ScrollView scroll,
            TextView videoTitleView,
            LinearLayout optionsList) {
        Utils.runOnBackgroundThread(() -> {
            DownloadStreamResolver.ResolvedVideo resolved = DownloadStreamResolver.resolve(videoId);
            Utils.runOnMainThreadNowOrLater(() -> {
                if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                spinner.setVisibility(View.GONE);
                scroll.setVisibility(View.VISIBLE);
                optionsList.removeAllViews();

                if (resolved.errorMessage != null || resolved.options.isEmpty()) {
                    videoTitleView.setText(resolved.errorMessage != null
                            ? resolved.errorMessage : "No streams available");
                    TextView retryBtn = DownloadManagerSheet.createActionPill(activity, "Retry", true);
                    retryBtn.setOnClickListener(v -> {
                        spinner.setVisibility(View.VISIBLE);
                        scroll.setVisibility(View.GONE);
                        videoTitleView.setText("Retrying...");
                        fetchFormats(activity, videoId, repo, dialog, spinner, scroll, videoTitleView, optionsList);
                    });
                    optionsList.addView(retryBtn);
                    return;
                }

                String channelSuffix = resolved.channel.isEmpty() ? "" : "\n" + resolved.channel;
                videoTitleView.setText(resolved.title + channelSuffix);

                for (DownloadFormatOption option : resolved.options) {
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Dim.dp12, Dim.dp12, Dim.dp12, Dim.dp12);
                    GradientDrawable rowBg = new GradientDrawable();
                    rowBg.setCornerRadius(Dim.dp(10));
                    rowBg.setColor(ThemeUtils.getCancelOrNeutralButtonBackgroundColor());
                    row.setBackground(rowBg);

                    TextView labelView = new TextView(activity);
                    labelView.setText(option.label);
                    labelView.setTextSize(15);
                    labelView.setTypeface(Typeface.DEFAULT_BOLD);
                    labelView.setTextColor(ThemeUtils.getDialogTitleColor());
                    row.addView(labelView, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    String container = option.extension.replace(".", "").toUpperCase();
                    String sizeText = option.estimatedBytes > 0
                            ? container + " • " + DownloadProgressMath.formatBytes(option.estimatedBytes)
                            : container;
                    TextView detailView = new TextView(activity);
                    detailView.setText(sizeText);
                    detailView.setTextSize(13);
                    detailView.setTextColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 185));
                    row.addView(detailView);

                    row.setOnClickListener(v -> {
                        DownloadManagerSheet.ensureNotificationPermission(activity);
                        DownloadTask task = repo.enqueue(
                                resolved.videoId,
                                resolved.title,
                                resolved.channel,
                                resolved.thumbnailUrl,
                                option
                        );
                        InAppDownloadEngine.cacheOption(task.id, option);
                        DownloadForegroundService.startQueue(activity);
                        dialog.dismiss();
                        Utils.showToastShort("Download started: " + option.label);
                    });

                    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rowLp.bottomMargin = Dim.dp(6);
                    optionsList.addView(row, rowLp);
                }
            });
        });
    }
}
