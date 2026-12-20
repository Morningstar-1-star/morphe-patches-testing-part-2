/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playback;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.videoplayer.PlayPauseIcons;
import app.morphe.extension.youtube.videoplayer.PlayerIcons;

/**
 * Keeps the native play/pause button visible at the top-left of the Modern 4 floating miniplayer.
 */
public final class TopLeftMiniplayerPlayPause implements ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {

    private static final int DEFAULT_BUTTON_SIZE = Dim.dp(32);
    private static final int DEFAULT_MARGIN = Dim.dp(8);
    private static final int MIN_MARGIN = Dim.dp(4);
    private static final int MAX_MARGIN = Dim.dp(20);
    private static final int CIRCLE_BG_COLOR = 0x99000000;

    private static volatile WeakReference<TopLeftMiniplayerPlayPause> current = new WeakReference<>(null);
    private static volatile WeakReference<View> latestCloseRef = new WeakReference<>(null);

    @Nullable
    private final ViewGroup overlay;
    private final ImageView action;
    @Nullable
    private ViewTreeObserver observer;
    private boolean backgroundStyled;
    private int lastAppliedPadding = -1;

    private TopLeftMiniplayerPlayPause(@Nullable ViewGroup overlay, ImageView action) {
        this.overlay = overlay;
        this.action = action;
    }

    public static void updateCloseButton(@Nullable View close) {
        if (close != null) {
            latestCloseRef = new WeakReference<>(close);
        }
    }

    public static void bind(@Nullable View overlayView, @Nullable View actionView, @Nullable View closeView) {
        updateCloseButton(closeView);
        if (!(actionView instanceof ImageView action)) return;

        ViewGroup parentOverlay = overlayView instanceof ViewGroup vg ? vg
                : (action.getParent() instanceof ViewGroup p ? p : null);

        TopLeftMiniplayerPlayPause previous = current.get();
        if (previous != null && previous.action == action) {
            previous.attachObserverIfNeeded();
            return;
        }
        if (previous != null) {
            previous.stop();
            previous.action.removeOnAttachStateChangeListener(previous);
        }

        TopLeftMiniplayerPlayPause controller = new TopLeftMiniplayerPlayPause(parentOverlay, action);
        current = new WeakReference<>(controller);
        action.addOnAttachStateChangeListener(controller);
        controller.attachObserverIfNeeded();
        controller.onPreDraw();
    }

    private void attachObserverIfNeeded() {
        if (observer == null) {
            observer = action.getViewTreeObserver();
            observer.addOnPreDrawListener(this);
        }
    }

    @Override
    public boolean onPreDraw() {
        try {
            if (PlayerType.getCurrent() != PlayerType.WATCH_WHILE_MINIMIZED) {
                return true;
            }

            ensureVisibleHierarchy();
            ensureStyled();
            positionTopLeft();
        } catch (Exception ex) {
            Logger.printDebug(() -> "TopLeftMiniplayerPlayPause onPreDraw failure", ex);
        }
        return true;
    }

    private void ensureVisibleHierarchy() {
        ViewParent p = action.getParent();
        while (p instanceof View parentView) {
            if (parentView.getVisibility() != View.VISIBLE) {
                parentView.setVisibility(View.VISIBLE);
            }
            if (parentView.getAlpha() != 1f) {
                parentView.setAlpha(1f);
            }
            if (parentView == overlay) break;
            p = parentView.getParent();
        }
        if (action.getVisibility() != View.VISIBLE) {
            action.setVisibility(View.VISIBLE);
        }
        if (action.getAlpha() != 1f) {
            action.setAlpha(1f);
        }
        if (!action.isClickable()) {
            action.setClickable(true);
        }
    }

    private void ensureStyled() {
        if (!backgroundStyled || action.getBackground() == null) {
            View close = latestCloseRef.get();
            Drawable bg = null;
            if (close != null && close.getBackground() != null
                    && close.getBackground().getConstantState() != null) {
                bg = close.getBackground().getConstantState().newDrawable(action.getResources()).mutate();
            }
            if (bg == null) {
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(CIRCLE_BG_COLOR);
                bg = circle;
            }
            action.setBackground(bg);
            action.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            action.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            backgroundStyled = true;
        }

        if (action.getDrawable() == null) {
            Drawable fallback = PlayerIcons.styledDrawable(PlayPauseIcons.PAUSE);
            if (fallback == null) {
                int iconId = ResourceUtils.getDrawableIdentifier("player_pause");
                if (iconId != 0) fallback = action.getContext().getDrawable(iconId);
            }
            if (fallback != null) {
                action.setImageDrawable(fallback);
            }
        }
    }

    private void positionTopLeft() {
        View close = latestCloseRef.get();
        View directParent = action.getParent() instanceof View v ? v : overlay;

        int targetSize = DEFAULT_BUTTON_SIZE;
        int topMargin = DEFAULT_MARGIN;
        int sideMargin = DEFAULT_MARGIN;

        if (close != null && close.getWidth() > 0) {
            targetSize = close.getWidth();
            topMargin = clamp(close.getTop(), MIN_MARGIN, MAX_MARGIN);
            if (directParent != null && directParent.getWidth() > 0 && close.getParent() == directParent) {
                sideMargin = clamp(directParent.getWidth() - close.getRight(), MIN_MARGIN, MAX_MARGIN);
            } else {
                sideMargin = topMargin;
            }
        }

        int pad = Math.max(Dim.dp(6), targetSize / 5);
        if (lastAppliedPadding != pad) {
            action.setPadding(pad, pad, pad, pad);
            lastAppliedPadding = pad;
        }

        ViewGroup.LayoutParams lp = action.getLayoutParams();
        if (lp != null && (lp.width != targetSize || lp.height != targetSize)) {
            lp.width = targetSize;
            lp.height = targetSize;
            action.setLayoutParams(lp);
        }

        if (Math.abs(action.getX() - sideMargin) > 0.5f) {
            action.setX(sideMargin);
        }
        if (Math.abs(action.getY() - topMargin) > 0.5f) {
            action.setY(topMargin);
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void stop() {
        if (observer != null) {
            if (observer.isAlive()) {
                observer.removeOnPreDrawListener(this);
            }
            observer = null;
        }
    }

    @Override
    public void onViewAttachedToWindow(View v) {
        attachObserverIfNeeded();
    }

    @Override
    public void onViewDetachedFromWindow(View v) {
        stop();
    }
}
