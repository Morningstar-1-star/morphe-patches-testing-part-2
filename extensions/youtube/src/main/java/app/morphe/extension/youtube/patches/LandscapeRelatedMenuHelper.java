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
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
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
import app.morphe.extension.youtube.patches.queue.NativePlaylistQueuePatch;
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

    private static boolean isLandscapeFullscreenPlayer(View view) {
        return PlayerType.getCurrent() == PlayerType.WATCH_WHILE_FULLSCREEN
                && view.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                && !isExcludedLandscapeContainer(view);
    }

    private static boolean isExcludedLandscapeContainer(View view) {
        // Exclude full-width Suggested Video / Up Next endscreen cards.
        int screenWidth = view.getResources().getDisplayMetrics().widthPixels;
        if (view.getWidth() > 0 && screenWidth > 0 && view.getWidth() > (screenWidth * 58) / 100) {
            return true;
        }
        if (hasEndscreenText(view, 0)) {
            return true;
        }

        ViewParent p = view.getParent();
        for (int i = 0; p != null && i < 16; i++) {
            String name = p.getClass().getName().toLowerCase(java.util.Locale.ROOT);
            if (name.contains("bottomsheet")
                    || name.contains("playlist")
                    || name.contains("queue")
                    || name.contains("sheetbottom")
                    || name.contains("autonav")
                    || name.contains("endscreen")
                    || name.contains("suggested")) {
                return true;
            }
            if (p instanceof View pv) {
                int id = pv.getId();
                if (id != View.NO_ID) {
                    try {
                        String entry = pv.getResources().getResourceEntryName(id)
                                .toLowerCase(java.util.Locale.ROOT);
                        if (entry.contains("playlist")
                                || entry.contains("queue")
                                || entry.contains("set_content")
                                || entry.contains("autonav")
                                || entry.contains("endscreen")
                                || entry.contains("suggested")
                                || entry.contains("countdown")
                                || entry.contains("up_next")
                                || entry.contains("engagement_panel")) {
                            return true;
                        }
                    } catch (Exception ignored) {
                    }
                }
                // Landscape playlist/queue side panel uses a vertical RecyclerView;
                // swipe-up related videos use a horizontal strip/carousel.
                if (pv instanceof android.support.v7.widget.RecyclerView rv) {
                    boolean canScrollV = rv.canScrollVertically(1) || rv.canScrollVertically(-1);
                    boolean canScrollH = rv.canScrollHorizontally(1) || rv.canScrollHorizontally(-1);
                    if (canScrollV && !canScrollH) {
                        return true;
                    }
                }
                if (pv.getWidth() > 0 && screenWidth > 0 && pv.getWidth() > (screenWidth * 58) / 100
                        && hasEndscreenText(pv, 0)) {
                    return true;
                }
            }
            p = p.getParent();
        }
        return false;
    }

    private static boolean hasEndscreenText(View view, int depth) {
        if (depth > 3) {
            return false;
        }
        if (view instanceof TextView tv) {
            CharSequence cs = tv.getText();
            if (cs != null) {
                String text = cs.toString().trim();
                if (text.equalsIgnoreCase("Play now")
                        || text.equalsIgnoreCase("Suggested video")
                        || text.equalsIgnoreCase("Up next")) {
                    return true;
                }
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                if (hasEndscreenText(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void detachOverlayIfStale(@Nullable View view) {
        if (view instanceof ViewGroup group) {
            View existing = group.findViewWithTag(MORE_BUTTON_TAG);
            if (existing != null && existing.getParent() instanceof ViewGroup parent) {
                parent.removeView(existing);
            }
        }
        if (view != null) {
            synchronized (CARD_MAP) {
                if (CARD_MAP.remove(view) != null) {
                    view.setOnLongClickListener(null);
                }
            }
        }
    }

    /**
     * Attaches quick actions and a horizontal 3-dots menu to classic landscape related overlay cards.
     */
    public static void attachIfRelatedOverlay(@Nullable TextView titleView, @Nullable String videoId) {
        try {
            if (!Settings.LANDSCAPE_RELATED_VIDEO_MENU.get()
                    || titleView == null
                    || videoId == null
                    || videoId.isEmpty()
                    || !isLandscapeFullscreenPlayer(titleView)) {
                detachOverlayIfStale(titleView == null ? null : findSuggestedCardContainer(titleView));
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
     * Attaches horizontal 3-dots &amp; quick Watch Later / Queue bar onto landscape fullscreen cards.
     */
    public static void bindLithoFullscreenCard(@Nullable View cardView,
                                               @Nullable String videoId,
                                               @Nullable String title) {
        try {
            if (!Settings.LANDSCAPE_RELATED_VIDEO_MENU.get()
                    || cardView == null
                    || videoId == null
                    || videoId.isEmpty()
                    || !isLandscapeFullscreenPlayer(cardView)) {
                detachOverlayIfStale(cardView);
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
            enlargeCardIfRequested(group);
            attachMoreButtonIfSupported(group, cardView);
        }
    }

    private static void enlargeCardIfRequested(ViewGroup cardGroup) {
        if (!Settings.LANDSCAPE_SWIPE_UP_ENLARGE.get()) {
            return;
        }
        ViewGroup.LayoutParams cardLp = cardGroup.getLayoutParams();
        int targetW = Dim.dp(248);
        if (cardLp != null && cardLp.width > 0 && cardLp.width < targetW) {
            cardLp.width = targetW;
            cardGroup.setLayoutParams(cardLp);
        }
        ImageView thumb = findFirstLargeImage(cardGroup, 0);
        if (thumb != null) {
            ViewGroup.LayoutParams thumbLp = thumb.getLayoutParams();
            if (thumbLp != null && thumbLp.width > 0 && thumbLp.width < targetW - Dim.dp(12)) {
                int w = targetW - Dim.dp(12);
                thumbLp.width = w;
                thumbLp.height = Math.round(w * 9f / 16f);
                thumb.setLayoutParams(thumbLp);
            }
        }
    }

    private static void attachMoreButtonIfSupported(ViewGroup cardGroup, View ownerCard) {
        View existing = cardGroup.findViewWithTag(MORE_BUTTON_TAG);
        if (existing != null) {
            existing.setTag(R_KEY_OWNER, ownerCard);
            return;
        }

        ViewGroup overlayHost = findOverlayCompatibleContainer(cardGroup);
        boolean directHost = false;
        if (overlayHost == null) {
            overlayHost = cardGroup;
            directHost = true;
        }

        Context context = overlayHost.getContext();
        LinearLayout actionStrip = new LinearLayout(context);
        actionStrip.setTag(MORE_BUTTON_TAG);
        actionStrip.setTag(R_KEY_OWNER, ownerCard);
        actionStrip.setOrientation(LinearLayout.HORIZONTAL);
        actionStrip.setGravity(Gravity.CENTER_VERTICAL);

        final int btnSize = Dim.dp(28);
        final int gap = Dim.dp(4);

        actionStrip.addView(createQuickActionIcon(context, 0,
                str("morphe_landscape_action_save_watch_later"), ownerCard,
                meta -> saveToWatchLaterAsync(meta.videoId), btnSize));

        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(btnSize, btnSize);
        qLp.setMarginStart(gap);
        View queueBtn = createQuickActionIcon(context, 1,
                str("morphe_queue_add_to_queue"), ownerCard,
                meta -> enqueueVideo(meta.videoId, true), btnSize);
        actionStrip.addView(queueBtn, qLp);

        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(btnSize, btnSize);
        mLp.setMarginStart(gap);
        View moreBtn = createQuickActionIcon(context, 2,
                str("morphe_landscape_related_menu_title"), ownerCard,
                meta -> showCardMenu(context, meta.videoId, meta.title), btnSize);
        actionStrip.addView(moreBtn, mLp);

        final int margin = Dim.dp(6);
        if (!directHost && overlayHost instanceof FrameLayout) {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            flp.setMargins(margin, margin, margin, margin);
            overlayHost.addView(actionStrip, flp);
        } else if (!directHost && overlayHost instanceof RelativeLayout) {
            RelativeLayout.LayoutParams rlp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_END);
            rlp.setMargins(margin, margin, margin, margin);
            overlayHost.addView(actionStrip, rlp);
        } else {
            // Litho ComponentHost or custom ViewGroup: add and position explicitly at top-right.
            overlayHost.addView(actionStrip, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            final ViewGroup hostRef = overlayHost;
            Runnable layoutStrip = () -> {
                int hw = hostRef.getWidth();
                if (hw <= 0) return;
                actionStrip.measure(
                        View.MeasureSpec.makeMeasureSpec(hw, View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.makeMeasureSpec(btnSize, View.MeasureSpec.EXACTLY));
                int sw = actionStrip.getMeasuredWidth();
                int sh = actionStrip.getMeasuredHeight();
                int left = Math.max(margin, hw - sw - margin);
                actionStrip.layout(left, margin, left + sw, margin + sh);
                actionStrip.bringToFront();
            };
            overlayHost.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> layoutStrip.run());
            overlayHost.post(layoutStrip);
        }
    }

    private static final int R_KEY_OWNER = 0x5A710001;

    private interface MetaAction {
        void run(CardMeta meta);
    }

    private static View createQuickActionIcon(
            Context context,
            int iconType,
            String description,
            View ownerCard,
            MetaAction action,
            int sizePx
    ) {
        FrameLayout btn = new FrameLayout(context);
        btn.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription(description);

        ImageView icon = new ImageView(context);
        icon.setImageDrawable(new ThreeDotsBadgeDrawable(iconType));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        btn.addView(icon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        btn.setOnClickListener(v -> {
            Object ownerObj = v.getParent() instanceof View p ? p.getTag(R_KEY_OWNER) : null;
            View key = ownerObj instanceof View ? (View) ownerObj : ownerCard;
            CardMeta meta;
            synchronized (CARD_MAP) {
                meta = CARD_MAP.get(key);
            }
            if (meta != null && meta.videoId != null && !meta.videoId.isEmpty()) {
                action.run(meta);
            }
        });
        return btn;
    }

    private static void enqueueVideo(String videoId, boolean playLast) {
        if (AddToQueuePatch.isNativeQueueEnabled()) {
            NativePlaylistQueuePatch.addThumbnailVideo(videoId, playLast);
        } else {
            LocalQueuePatch.add(videoId, !playLast);
        }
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
            current = group;
            if (group.getWidth() >= 100 * density && group.getHeight() < screenHeight * 0.7f
                    && depth >= 1) {
                return current;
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
                    str("morphe_downloads_title"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        DownloadsPatch.downloadVideoWithoutAppButton(videoId);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_landscape_action_save_watch_later"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        saveToWatchLaterAsync(videoId);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_queue_play_next"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        enqueueVideo(videoId, false);
                    }));
            mainLayout.addView(createActionRow(context,
                    str("morphe_queue_play_last"), () -> {
                        dismissQuietly(dialogHolder[0]);
                        enqueueVideo(videoId, true);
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

    public static void saveToWatchLaterAsync(String videoId) {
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
                            ? str("morphe_save_to_watch_later_error_toast")
                            : err;
                }
                Utils.runOnMainThread(() -> Utils.showToastShort(msg));
            } catch (Exception ex) {
                Logger.printException(() -> "saveToWatchLaterAsync failure", ex);
                Utils.runOnMainThread(() ->
                        Utils.showToastShort(str("morphe_save_to_watch_later_error_toast")));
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
        private final int iconType;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path iconPath = new Path();

        ThreeDotsBadgeDrawable(int iconType) {
            this.iconType = iconType;
            bgPaint.setColor(0xB8101014);
            borderPaint.setColor(0x66FFFFFF);
            borderPaint.setStyle(Paint.Style.STROKE);
            dotPaint.setColor(Color.WHITE);
            linePaint.setColor(Color.WHITE);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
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

            if (iconType == 0) {
                // Watch Later clock icon
                float r = radius * 0.44f;
                linePaint.setStrokeWidth(Math.max(1.6f, radius * 0.14f));
                canvas.drawCircle(cx, cy, r, linePaint);
                iconPath.reset();
                iconPath.moveTo(cx, cy - r * 0.55f);
                iconPath.lineTo(cx, cy);
                iconPath.lineTo(cx + r * 0.45f, cy + r * 0.2f);
                canvas.drawPath(iconPath, linePaint);
            } else if (iconType == 1) {
                // Add to Queue (+ plus icon)
                float arm = radius * 0.40f;
                linePaint.setStrokeWidth(Math.max(1.8f, radius * 0.16f));
                canvas.drawLine(cx - arm, cy, cx + arm, cy, linePaint);
                canvas.drawLine(cx, cy - arm, cx, cy + arm, linePaint);
            } else {
                // Vertical three dots
                float dotR = Math.max(1.5f, radius * 0.13f);
                float spacing = radius * 0.38f;
                canvas.drawCircle(cx, cy - spacing, dotR, dotPaint);
                canvas.drawCircle(cx, cy, dotR, dotPaint);
                canvas.drawCircle(cx, cy + spacing, dotR, dotPaint);
            }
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
