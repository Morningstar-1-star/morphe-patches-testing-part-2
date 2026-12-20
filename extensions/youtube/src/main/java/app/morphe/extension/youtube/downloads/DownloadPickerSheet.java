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
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.downloads.DownloadClipRange;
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
import app.morphe.extension.youtube.patches.VideoInformation;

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

        LinearLayout mainLayout = SheetBottomDialog.createMainLayout(activity);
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

        SheetBottomDialog.SlideDialog dialog = SheetBottomDialog.createSlideDialog(activity, mainLayout);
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

                String effectiveTitle = (resolved.title == null || resolved.title.isEmpty() || resolved.title.equals(resolved.videoId))
                        && resolved.videoId.equals(VideoInformation.getVideoId())
                        && VideoInformation.getVideoTitle() != null
                        && !VideoInformation.getVideoTitle().isEmpty()
                        ? VideoInformation.getVideoTitle()
                        : resolved.title;
                String effectiveChannel = (resolved.channel == null || resolved.channel.isEmpty())
                        && resolved.videoId.equals(VideoInformation.getVideoId())
                        && VideoInformation.getChannelName() != null
                        ? VideoInformation.getChannelName()
                        : resolved.channel;
                String channelSuffix = effectiveChannel.isEmpty() ? "" : "\n" + effectiveChannel;
                videoTitleView.setText(effectiveTitle + channelSuffix);

                final boolean[] clipMode = {false};
                final long durationMs = resolved.durationMs > 0L
                        ? resolved.durationMs
                        : (resolved.videoId.equals(VideoInformation.getVideoId())
                                ? Math.max(0L, VideoInformation.getVideoLength()) : 0L);

                // Clip mode toggle & Start/End time selector row.
                LinearLayout clipCard = new LinearLayout(activity);
                clipCard.setOrientation(LinearLayout.VERTICAL);
                clipCard.setPadding(Dim.dp10, Dim.dp8, Dim.dp10, Dim.dp8);
                GradientDrawable clipBg = new GradientDrawable();
                clipBg.setCornerRadius(Dim.dp(10));
                clipBg.setColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 18));
                clipCard.setBackground(clipBg);
                LinearLayout.LayoutParams clipCardLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clipCardLp.bottomMargin = Dim.dp8;

                LinearLayout modeRow = new LinearLayout(activity);
                modeRow.setOrientation(LinearLayout.HORIZONTAL);
                modeRow.setGravity(Gravity.CENTER_VERTICAL);
                TextView fullPill = DownloadManagerSheet.createActionPill(activity, "Full video", true);
                TextView clipPill = DownloadManagerSheet.createActionPill(activity, "Clip range", false);
                LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pillLp.rightMargin = Dim.dp6;
                modeRow.addView(fullPill, pillLp);
                modeRow.addView(clipPill);
                clipCard.addView(modeRow);

                LinearLayout inputsRow = new LinearLayout(activity);
                inputsRow.setOrientation(LinearLayout.HORIZONTAL);
                inputsRow.setGravity(Gravity.CENTER_VERTICAL);
                inputsRow.setVisibility(View.GONE);
                LinearLayout.LayoutParams inRowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                inRowLp.topMargin = Dim.dp8;

                EditText startInput = new EditText(activity);
                startInput.setHint("Start (0:00)");
                startInput.setText("0:00");
                startInput.setSingleLine();
                startInput.setTextSize(13);
                startInput.setTextColor(ThemeUtils.getDialogTitleColor());
                startInput.setHintTextColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 130));

                EditText endInput = new EditText(activity);
                endInput.setHint("End (1:00)");
                long defaultEndMs = durationMs > 0L ? Math.min(durationMs, 60_000L) : 60_000L;
                if (resolved.videoId.equals(VideoInformation.getVideoId()) && VideoInformation.getVideoTime() > 5_000L) {
                    long cur = VideoInformation.getVideoTime();
                    startInput.setText(DownloadClipRange.formatMs(Math.max(0L, cur - 15_000L)));
                    defaultEndMs = durationMs > 0L ? Math.min(durationMs, cur + 15_000L) : (cur + 15_000L);
                }
                endInput.setText(DownloadClipRange.formatMs(defaultEndMs));
                endInput.setSingleLine();
                endInput.setTextSize(13);
                endInput.setTextColor(ThemeUtils.getDialogTitleColor());
                endInput.setHintTextColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 130));

                TextView startNowBtn = DownloadManagerSheet.createActionPill(activity, "Now", false);
                TextView endNowBtn = DownloadManagerSheet.createActionPill(activity, "Now", false);

                inputsRow.addView(startInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                inputsRow.addView(startNowBtn, pillLp);
                inputsRow.addView(endInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                inputsRow.addView(endNowBtn);
                clipCard.addView(inputsRow, inRowLp);

                TextView clipHint = new TextView(activity);
                clipHint.setTextSize(11.5f);
                clipHint.setVisibility(View.GONE);
                clipHint.setPadding(0, Dim.dp(4), 0, 0);
                clipHint.setTextColor(DownloadManagerSheet.withAlpha(ThemeUtils.getDialogTextColor(), 190));
                clipCard.addView(clipHint);

                optionsList.addView(clipCard, clipCardLp);

                final List<TextView> detailViews = new ArrayList<>();
                Runnable refreshClipPreview = () -> {
                    long sMs = DownloadClipRange.parseTimeToMs(startInput.getText().toString());
                    long eMs = DownloadClipRange.parseTimeToMs(endInput.getText().toString());
                    long[] norm = clipMode[0] ? DownloadClipRange.normalizeRange(sMs, eMs, durationMs) : null;
                    if (clipMode[0]) {
                        if (norm == null) {
                            clipHint.setText("Enter valid start < end (e.g. 1:15 to 2:40)");
                        } else {
                            String dur = durationMs > 0L ? " / " + DownloadClipRange.formatMs(durationMs) : "";
                            clipHint.setText("Selected segment: " + DownloadClipRange.formatMs(norm[0])
                                    + " – " + DownloadClipRange.formatMs(norm[1])
                                    + " (" + DownloadClipRange.formatMs(norm[1] - norm[0]) + ")" + dur);
                        }
                    }
                    for (int i = 0; i < resolved.options.size() && i < detailViews.size(); i++) {
                        DownloadFormatOption opt = resolved.options.get(i);
                        String container = opt.extension.replace(".", "").toUpperCase();
                        long shownBytes = opt.estimatedBytes;
                        if (norm != null && shownBytes > 0L) {
                            shownBytes = DownloadClipRange.estimateClipBytes(shownBytes, durationMs, norm[0], norm[1]);
                        }
                        detailViews.get(i).setText(shownBytes > 0
                                ? container + " • " + DownloadProgressMath.formatBytes(shownBytes)
                                : container);
                    }
                };

                startNowBtn.setOnClickListener(v -> {
                    long cur = Math.max(0L, VideoInformation.getVideoTime());
                    startInput.setText(DownloadClipRange.formatMs(cur));
                });
                endNowBtn.setOnClickListener(v -> {
                    long cur = Math.max(1_000L, VideoInformation.getVideoTime());
                    endInput.setText(DownloadClipRange.formatMs(cur));
                });

                TextWatcher watcher = new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable s) {
                        refreshClipPreview.run();
                    }
                };
                startInput.addTextChangedListener(watcher);
                endInput.addTextChangedListener(watcher);

                fullPill.setOnClickListener(v -> {
                    clipMode[0] = false;
                    inputsRow.setVisibility(View.GONE);
                    clipHint.setVisibility(View.GONE);
                    styleModePill(fullPill, true);
                    styleModePill(clipPill, false);
                    refreshClipPreview.run();
                });
                clipPill.setOnClickListener(v -> {
                    clipMode[0] = true;
                    inputsRow.setVisibility(View.VISIBLE);
                    clipHint.setVisibility(View.VISIBLE);
                    styleModePill(fullPill, false);
                    styleModePill(clipPill, true);
                    refreshClipPreview.run();
                });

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
                    detailViews.add(detailView);
                    row.addView(detailView);

                    row.setOnClickListener(v -> {
                        long clipStartMs = -1L;
                        long clipEndMs = -1L;
                        if (clipMode[0]) {
                            long parsedStart = DownloadClipRange.parseTimeToMs(startInput.getText().toString());
                            long parsedEnd = DownloadClipRange.parseTimeToMs(endInput.getText().toString());
                            long[] norm = DownloadClipRange.normalizeRange(parsedStart, parsedEnd, durationMs);
                            if (norm == null) {
                                Utils.showToastShort("Enter valid start and end times (e.g. 0:30 to 1:45)");
                                return;
                            }
                            clipStartMs = norm[0];
                            clipEndMs = norm[1];
                        }
                        DownloadManagerSheet.ensureNotificationPermission(activity);
                        DownloadTask task = repo.enqueueClip(
                                resolved.videoId,
                                effectiveTitle,
                                effectiveChannel,
                                resolved.thumbnailUrl,
                                option,
                                clipStartMs,
                                clipEndMs,
                                durationMs
                        );
                        InAppDownloadEngine.cacheOption(task.id, option);
                        DownloadForegroundService.startQueue(activity);
                        dialog.dismiss();
                        String msg = clipStartMs >= 0L
                                ? "Downloading clip " + DownloadClipRange.formatMs(clipStartMs)
                                + "–" + DownloadClipRange.formatMs(clipEndMs)
                                : "Download started: " + option.label;
                        Utils.showToastShort(msg);
                    });

                    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rowLp.bottomMargin = Dim.dp(6);
                    optionsList.addView(row, rowLp);
                }
            });
        });
    }

    private static void styleModePill(TextView pill, boolean active) {
        if (pill.getBackground() instanceof GradientDrawable bg) {
            bg.setColor(active
                    ? ThemeUtils.getOkButtonBackgroundColor()
                    : ThemeUtils.getDialogBackgroundColor());
        }
    }
}
