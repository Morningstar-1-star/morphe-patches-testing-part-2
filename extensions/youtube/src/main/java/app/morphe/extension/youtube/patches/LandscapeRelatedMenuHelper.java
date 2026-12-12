/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.patches.utils.requests.SaveToWatchLaterRequest;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;

/**
 * Adds a 3-dots quick menu &amp; long-press actions (Watch Later, Queue, Copy/Share link)
 * to landscape fullscreen swipe-up related video cards.
 */
@SuppressWarnings("unused")
public final class LandscapeRelatedMenuHelper {

    private static final String MORE_BUTTON_TAG = "morphe_landscape_related_more_btn";
    private static final int DIALOG_ANIM_MS = 220;

    private static final Map<View, CardMeta> CARD_MAP =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final class CardMeta {
        volatile String videoId;
        @Nullable
        volatile String title;

        CardMeta(String videoId, @Nullable String title) {
            this.videoId = videoId;
            this.title = title;
        }
    }

    private LandscapeRelatedMenuHelper() {
    }

    /**
     * Attaches a 3-dots button and long-press menu to classic landscape related overlay cards
     * bound through SuggestedVideoEndScreenBindFingerprint.
     */
    public static void attachIfRelatedOverlay(@Nullable TextView titleView, @Nullable String videoId) {
        try {
            if (!Settings.LANDSCAPE_RELATED_VIDEO_MENU.get()
                    || titleView == null
                    || videoId == null
                    || videoId.isEmpty()
                    || !PlayerType.getCurrent().isMaximizedOrFullscreen()) {
                return;
            }

            View cardView = findSuggestedCardContainer(titleView);
            if (cardView == null) {
                return;
            }

            CharSequence rawTitle = titleView.getText();
            String title = rawTitle == null ? null : rawTitle.toString().trim();
            bindCardView(cardView, videoId, title);
        } catch (Exception ex) {
            Logger.printException(() -> "attachIfRelatedOverlay failure", ex);
        }
    }

    /**
     * Attaches long-press menu onto Litho fullscreen related cards when active.
     */
    public static void bindLithoFullscreenCard(@Nullable View cardView,
                                               @Nullable String videoId,
                                               @Nullable String title) {
        try {
            if (!Settings.LANDSCAPE_RELATED_VIDEO_MENU.get()
                    || cardView == null
                    || videoId == null
                    || videoId.isEmpty()
                    || !PlayerType.getCurrent().isMaximizedOrFullscreen()) {
                return;
            }
            bindCardView(cardView, videoId, title);
        } catch (Exception ex) {
            Logger.printException(() -> "bindLithoFullscreenCard failure", ex);
        }
    }

    private static void bindCardView(View cardView, String videoId, @Nullable String title) {
        synchronized (CARD_MAP) {
            CardMeta meta = CARD_MAP.get(cardView);
            if (meta == null) {
                meta = new CardMeta(videoId, title);
                CARD_MAP.put(cardView, meta);
            } else {
                meta.videoId = videoId;
                if (title != null && !title.isEmpty()) {
                    meta.title = title;
                }
            }
        }

        cardView.setLongClickable(true);
        cardView.setOnLongClickListener(v -> {
            CardMeta meta;
            synchronized (CARD_MAP) {
                meta = CARD_MAP.get(v);
            }
            if (meta == null || meta.videoId == null || meta.videoId.isEmpty()) {
                return false;
            }
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showCardMenu(v.getContext(), meta.videoId, meta.title);
            return true;
        });

        if (cardView instanceof ViewGroup group) {
            attachMoreButtonIfSupported(group, cardView);
        }
    }

    private static void attachMoreButtonIfSupported(ViewGroup cardGroup, View ownerCard) {
        View existing = cardGroup.findViewWithTag(MORE_BUTTON_TAG);
        if (existing != null) {
            return;
        }

        ViewGroup overlayHost = findOverlayCompatibleContainer(cardGroup);
        if (overlayHost == null) {
            return;
        }

        Context context = overlayHost.getContext();
        FrameLayout button = new FrameLayout(context);
        button.setTag(MORE_BUTTON_TAG);
        button.setClickable(true);
        button.setFocusable(true);
        button.setContentDescription(str("morphe_landscape_related_menu_title"));

        ImageView dotsView = new ImageView(context);
        dotsView.setImageDrawable(new ThreeDotsBadgeDrawable());
        dotsView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.addView(dotsView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        button.setOnClickListener(v -> {
            CardMeta meta;
            synchronized (CARD_MAP) {
                meta = CARD_MAP.get(ownerCard);
            }
            if (meta != null && meta.videoId != null && !meta.videoId.isEmpty()) {
                showCardMenu(v.getContext(), meta.videoId, meta.title);
            }
        });

        final int size = Dim.dp(28);
        final int margin = Dim.dp(6);
        ViewGroup.LayoutParams lp;
        if (overlayHost instanceof FrameLayout) {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
            flp.setMargins(margin, margin, margin, margin);
            lp = flp;
        } else if (overlayHost instanceof RelativeLayout) {
            RelativeLayout.LayoutParams rlp = new RelativeLayout.LayoutParams(size, size);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_END);
            rlp.setMargins(margin, margin, margin, margin);
            lp = rlp;
        } else {
            return;
        }

        overlayHost.addView(button, lp);
    }

    @Nullable
    private static ViewGroup findOverlayCompatibleContainer(ViewGroup root) {
        // Prefer the thumbnail wrapper (FrameLayout or RelativeLayout) so adding a top-end button
        // never alters LinearLayout stacking of metadata rows below the thumbnail.
        ImageView firstThumb = findFirstLargeImage(root, 0);
        if (firstThumb != null && firstThumb.getParent() instanceof ViewGroup parent
                && (parent instanceof FrameLayout || parent instanceof RelativeLayout)) {
            return parent;
        }
        if (root instanceof FrameLayout || root instanceof RelativeLayout) {
            return root;
        }
        return null;
    }

    @Nullable
    private static ImageView findFirstLargeImage(ViewGroup group, int depth) {
        if (depth > 3) {
            return null;
        }
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View child = group.getChildAt(i);
            if (child instanceof ImageView img && img.getWidth() >= Dim.dp(80)) {
                return img;
            }
            if (child instanceof ViewGroup subGroup) {
                ImageView found = findFirstLargeImage(subGroup, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Nullable
    private static View findSuggestedCardContainer(View titleView) {
        final float density = titleView.getResources().getDisplayMetrics().density;
        final int screenHeight = titleView.getResources().getDisplayMetrics().heightPixels;
        View current = titleView;
        for (int depth = 0; depth < 4; depth++) {
            ViewParent parent = current.getParent();
            if (!(parent instanceof ViewGroup group)) {
                break;
            }
            String parentClass = group.getClass().getName();
            if (parentClass.contains("RecyclerView") || parentClass.contains("HorizontalScrollView")) {
                return current;
            }
            if (group.getWidth() >= 100 * density && group.getHeight() < screenHeight * 0.7f
                    && depth >= 1) {
                current = group;
            } else {
                current = group;
            }
        }
        return current != titleView ? current : null;
    }

    public static void showCardMenu(@NonNull Context callerContext,
                                    @NonNull String videoId,
                                    @Nullable String title) {
        try {
            final android.app.Activity context =
                    app.morphe.extension.youtube.downloads.DownloadManagerSheet.findLiveActivity(callerContext);
            if (context == null) {
                return;
            }
            LinearLayout mainLayout = SheetBottomDialog.createMainLayout(context, null);
            mainLayout.setPadding(Dim.dp16, Dim.dp12, Dim.dp16, Dim.dp16);

            // Handle pill
            View handle = new View(context);
            GradientDrawable handleBg = new GradientDrawable();
            handleBg.setCornerRadius(Dim.dp(3));
            handleBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 64));
            handle.setBackground(handleBg);
            LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
            handleLp.gravity = Gravity.CENTER_HORIZONTAL;
            handleLp.bottomMargin = Dim.dp(10);
            mainLayout.addView(handle, handleLp);

            TextView titleView = new TextView(context);
            titleView.setText((title == null || title.isEmpty())
                    ? str("morphe_landscape_related_menu_title")
                    : title);
            titleView.setTextSize(15);
            titleView.setTypeface(Typeface.DEFAULT_BOLD);
            titleView.setTextColor(ThemeUtils.getDialogTitleColor());
            titleView.setMaxLines(2);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.bottomMargin = Dim.dp(10);
            mainLayout.addView(titleView, titleLp);

            Dialog[] dialogHolder = new Dialog[1];

            mainLayout.addView(createActionRow(context,
                    str("morphe_landscape_action_save_watch_later"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        saveToWatchLaterAsync(videoId);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_queue_play_next"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        LocalQueuePatch.add(videoId, true);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_queue_play_last"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        LocalQueuePatch.add(videoId, false);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_landscape_action_play_now"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        openVideo(context, videoId);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_landscape_action_copy_link"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        Utils.setClipboard("https://youtu.be/" + videoId);
                        Utils.showToastShort(str("morphe_landscape_action_link_copied"));
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_landscape_action_share"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        shareVideo(context, videoId, title);
                    }));

            Dialog dialog = SheetBottomDialog.createSlideDialog(context, mainLayout, DIALOG_ANIM_MS);
            dialogHolder[0] = dialog;
            dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "showCardMenu failure", ex);
        }
    }

    private static TextView createActionRow(Context context, String label, Runnable onClick) {
        TextView row = new TextView(context);
        row.setText(label);
        row.setTextSize(14);
        row.setTypeface(Typeface.DEFAULT_BOLD);
        row.setTextColor(ThemeUtils.getDialogTitleColor());
        row.setPadding(Dim.dp12, Dim.dp12, Dim.dp12, Dim.dp12);
        row.setClickable(true);
        row.setFocusable(true);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dim.dp(10));
        bg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 18));
        row.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Dim.dp6;
        row.setLayoutParams(lp);
        row.setOnClickListener(v -> onClick.run());
        return row;
    }

    private static void saveToWatchLaterAsync(String videoId) {
        Utils.runOnBackgroundThread(() -> {
            try {
                SaveToWatchLaterRequest request = SaveToWatchLaterRequest.fetchRequest(
                        videoId, AuthUtils.getRequestHeader());
                Boolean ok = request.getResult();
                final String msg;
                if (Boolean.TRUE.equals(ok)) {
                    msg = str("morphe_landscape_action_saved_watch_later");
                } else {
                    String err = request.getLastError();
                    msg = (err == null || err.isEmpty())
                            ? str("morphe_save_to_watch_later_failed")
                            : err;
                }
                Utils.runOnMainThread(() -> Utils.showToastShort(msg));
            } catch (Exception ex) {
                Logger.printException(() -> "saveToWatchLaterAsync failure", ex);
                Utils.runOnMainThread(() ->
                        Utils.showToastShort(str("morphe_save_to_watch_later_failed")));
            }
        });
    }

    private static void openVideo(Context context, String videoId) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.youtube.com/watch?v=" + videoId));
            intent.setPackage(context.getPackageName());
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "openVideo failure", ex);
        }
    }

    private static void shareVideo(Context context, String videoId, @Nullable String title) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            if (title != null && !title.isEmpty()) {
                send.putExtra(Intent.EXTRA_SUBJECT, title);
            }
            send.putExtra(Intent.EXTRA_TEXT, "https://youtu.be/" + videoId);
            Intent chooser = Intent.createChooser(send, str("morphe_landscape_action_share"));
            if (!(context instanceof Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(chooser);
        } catch (Exception ex) {
            Logger.printException(() -> "shareVideo failure", ex);
        }
    }

    private static void dismissQuietly(@Nullable Dialog dialog) {
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private static final class ThreeDotsBadgeDrawable extends Drawable {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ThreeDotsBadgeDrawable() {
            bgPaint.setColor(0xA6101014);
            borderPaint.setColor(0x55FFFFFF);
            borderPaint.setStyle(Paint.Style.STROKE);
            dotPaint.setColor(Color.WHITE);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float radius = Math.min(w, h) / 2f;
            canvas.drawCircle(cx, cy, Math.max(0f, radius - 1f), bgPaint);
            borderPaint.setStrokeWidth(Math.max(1f, radius * 0.08f));
            canvas.drawCircle(cx, cy, Math.max(0f, radius - 1f), borderPaint);

            float dotR = Math.max(1.5f, radius * 0.13f);
            float spacing = radius * 0.38f;
            canvas.drawCircle(cx, cy - spacing, dotR, dotPaint);
            canvas.drawCircle(cx, cy, dotR, dotPaint);
            canvas.drawCircle(cx, cy + spacing, dotR, dotPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            bgPaint.setAlpha(alpha);
            dotPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
        }

        @Deprecated
        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
