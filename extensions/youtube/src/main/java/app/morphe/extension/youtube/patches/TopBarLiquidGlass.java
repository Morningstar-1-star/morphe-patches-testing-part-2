/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.Setting;
import app.morphe.extension.shared.settings.preference.SeekBarPreference;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.glass.GlassBackdrop;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.NavigationBar;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * Applies additive iOS-style monochrome Liquid Glass chrome to the upper navigation toolbar
 * and feed header/filter chip row, synced automatically with light/dark theme.
 */
@SuppressWarnings("unused")
public final class TopBarLiquidGlass {

    private static final float CHIP_HEIGHT_MAX_DP = 76f;
    private static final Map<FrameLayout, WeakReference<HeaderLiquidDrawable>> ATTACHED_TOOLBARS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Drawable> ORIGINAL_BACKGROUNDS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile boolean listenersRegistered;
    @SuppressWarnings("FieldCanBeLocal")
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_LISTENER =
            (prefs, key) -> {
                if (Settings.TOP_BAR_LIQUID_GLASS.key.equals(key)
                        || Settings.NAVIGATION_BAR_GLASS_OPACITY.key.equals(key)) {
                    invalidateAll();
                }
            };

    private TopBarLiquidGlass() {
    }

    /**
     * Attaches upper-bar &amp; filter-chip Liquid Glass styling when {@link Settings#TOP_BAR_LIQUID_GLASS} is enabled.
     */
    public static void attach(@Nullable FrameLayout toolbarContainer) {
        if (toolbarContainer == null) {
            return;
        }
        try {
            ensureListeners();
            if (ATTACHED_TOOLBARS.containsKey(toolbarContainer)) {
                invalidateAll();
                return;
            }

            Drawable originalBg = toolbarContainer.getBackground();
            if (!(originalBg instanceof HeaderLiquidDrawable)) {
                ORIGINAL_BACKGROUNDS.put(toolbarContainer, originalBg);
            }

            HeaderLiquidDrawable drawable = new HeaderLiquidDrawable(toolbarContainer);
            ATTACHED_TOOLBARS.put(toolbarContainer, new WeakReference<>(drawable));

            final int[] lastFilterState = new int[3]; // [0]: theme+size hash, [1]: parent state, [2]: 1 if restored
            final long[] lastFilterSyncMs = new long[1];
            ViewTreeObserver.OnPreDrawListener preDraw = () -> {
                try {
                    if (!Settings.TOP_BAR_LIQUID_GLASS.get() || ShortsPlayerState.isOpen()) {
                        if (lastFilterState[2] == 0 || toolbarContainer.getBackground() == drawable) {
                            restoreToolbar(toolbarContainer, drawable);
                            lastFilterState[2] = 1;
                            lastFilterState[0] = 0;
                        }
                        return true;
                    }
                    lastFilterState[2] = 0;
                    boolean drawableJustAttached = false;
                    if (toolbarContainer.getBackground() != drawable) {
                        Drawable current = toolbarContainer.getBackground();
                        if (!(current instanceof HeaderLiquidDrawable) && current != null) {
                            ORIGINAL_BACKGROUNDS.put(toolbarContainer, current);
                        }
                        toolbarContainer.setBackground(drawable);
                        drawableJustAttached = true;
                    }
                    final int themeSizeHash = (Utils.isDarkModeEnabled() ? 1 : 0)
                            | (toolbarContainer.getWidth() << 1)
                            ^ (toolbarContainer.getHeight() << 13);
                    if (drawableJustAttached || themeSizeHash != lastFilterState[0]) {
                        drawable.updateThemeState();
                    }
                    final android.view.ViewParent parent = toolbarContainer.getParent();
                    final int parentState = (parent instanceof ViewGroup vg ? vg.getChildCount() : 0)
                            ^ System.identityHashCode(parent);
                    final long now = android.os.SystemClock.uptimeMillis();
                    if (drawableJustAttached
                            || themeSizeHash != lastFilterState[0]
                            || parentState != lastFilterState[1]
                            || now - lastFilterSyncMs[0] >= 250L) {
                        lastFilterState[0] = themeSizeHash;
                        lastFilterState[1] = parentState;
                        lastFilterSyncMs[0] = now;
                        styleAdjacentFilterBars(toolbarContainer);
                    }
                } catch (Exception ex) {
                    Logger.printException(() -> "TopBarLiquidGlass preDraw failure", ex);
                }
                return true;
            };

            toolbarContainer.getViewTreeObserver().addOnPreDrawListener(preDraw);
            toolbarContainer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(@NonNull View v) {
                }

                @Override
                public void onViewDetachedFromWindow(@NonNull View v) {
                    ATTACHED_TOOLBARS.remove(toolbarContainer);
                    ORIGINAL_BACKGROUNDS.remove(toolbarContainer);
                }
            });
            toolbarContainer.post(toolbarContainer::invalidate);
        } catch (Exception ex) {
            Logger.printException(() -> "TopBarLiquidGlass attach failure", ex);
        }
    }

    private static void ensureListeners() {
        if (listenersRegistered) {
            return;
        }
        listenersRegistered = true;
        NavigationBar.addOnNavigationButtonChangedListener(button -> invalidateAll());
        ShortsPlayerState.getOnChange().addObserver((Boolean open) -> invalidateAll());
        if (Setting.preferences != null && Setting.preferences.preferences != null) {
            Setting.preferences.preferences.registerOnSharedPreferenceChangeListener(PREFS_LISTENER);
        }
    }

    private static void invalidateAll() {
        Utils.runOnMainThreadNowOrLater(() -> {
            synchronized (ATTACHED_TOOLBARS) {
                for (Map.Entry<FrameLayout, WeakReference<HeaderLiquidDrawable>> entry : ATTACHED_TOOLBARS.entrySet()) {
                    FrameLayout toolbar = entry.getKey();
                    HeaderLiquidDrawable d = entry.getValue().get();
                    if (toolbar != null && d != null) {
                        d.forceInvalidateStyle();
                        toolbar.invalidate();
                    }
                }
            }
        });
    }

    private static void restoreToolbar(FrameLayout toolbarContainer, HeaderLiquidDrawable drawable) {
        if (toolbarContainer.getBackground() == drawable) {
            Drawable orig = ORIGINAL_BACKGROUNDS.get(toolbarContainer);
            toolbarContainer.setBackground(orig);
            restoreAdjacentFilterBars(toolbarContainer);
        }
    }

    private static void restoreAdjacentFilterBars(FrameLayout toolbarContainer) {
        ViewParent parent = toolbarContainer.getParent();
        if (!(parent instanceof ViewGroup headerGroup)) {
            return;
        }
        restoreViewTreeBackgrounds(headerGroup);
        if (headerGroup.getParent() instanceof ViewGroup grandParent
                && grandParent.getClass().getName().contains("AppBarLayout")) {
            restoreViewTreeBackgrounds(grandParent);
        }
    }

    private static void restoreViewTreeBackgrounds(ViewGroup group) {
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View child = group.getChildAt(i);
            Drawable bg = child.getBackground();
            if (bg instanceof FilterBarGlassDrawable || bg instanceof ChipPillDrawable) {
                child.setBackground(ORIGINAL_BACKGROUNDS.get(child));
            }
            if (child instanceof ViewGroup sub) {
                restoreViewTreeBackgrounds(sub);
            }
        }
    }

    private static void styleAdjacentFilterBars(FrameLayout toolbarContainer) {
        ViewParent parent = toolbarContainer.getParent();
        if (!(parent instanceof ViewGroup headerGroup)) {
            return;
        }
        final float maxChipBarHeight = Dim.dp(CHIP_HEIGHT_MAX_DP);
        for (int i = 0, count = headerGroup.getChildCount(); i < count; i++) {
            View sibling = headerGroup.getChildAt(i);
            if (sibling == toolbarContainer || sibling.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (sibling.getHeight() > 0 && sibling.getHeight() <= maxChipBarHeight
                    && (sibling instanceof ViewGroup)) {
                styleFilterBarRow((ViewGroup) sibling, 0);
            }
        }
        if (headerGroup.getParent() instanceof ViewGroup grandParent
                && grandParent.getClass().getName().contains("AppBarLayout")) {
            for (int i = 0, count = grandParent.getChildCount(); i < count; i++) {
                View sibling = grandParent.getChildAt(i);
                if (sibling.getVisibility() == View.VISIBLE
                        && sibling.getHeight() > 0
                        && sibling.getHeight() <= maxChipBarHeight
                        && sibling instanceof ViewGroup sub) {
                    styleFilterBarRow(sub, 0);
                }
            }
        }
    }

    private static void styleFilterBarRow(ViewGroup group, int depth) {
        if (depth > 3) {
            return;
        }
        if (group.getClass().getName().contains("RecyclerView")
                || group instanceof HorizontalScrollView) {
            if (!(group.getBackground() instanceof FilterBarGlassDrawable)) {
                ORIGINAL_BACKGROUNDS.put(group, group.getBackground());
                group.setBackground(new FilterBarGlassDrawable());
            } else {
                ((FilterBarGlassDrawable) group.getBackground()).updateThemeState();
            }
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                View child = group.getChildAt(i);
                if (child.getVisibility() == View.VISIBLE) {
                    polishChipView(child);
                }
            }
            return;
        }
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup sub && child.getVisibility() == View.VISIBLE) {
                styleFilterBarRow(sub, depth + 1);
            }
        }
    }

    private static void polishChipView(View chip) {
        if (chip.getHeight() <= 0 || chip.getWidth() <= 0 || chip.getHeight() > Dim.dp(56)) {
            return;
        }
        if (chip.getBackground() instanceof ChipPillDrawable existing) {
            existing.updateColors(chip.isSelected());
            return;
        }
        if (chip instanceof TextView || (chip instanceof ViewGroup group && group.getChildCount() <= 3)) {
            ORIGINAL_BACKGROUNDS.put(chip, chip.getBackground());
            chip.setBackground(new ChipPillDrawable(chip.isSelected()));
        }
    }

    private static final class HeaderLiquidDrawable extends Drawable {
        private final WeakReference<View> hostRef;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edgeLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();
        private final Path clipPath = new Path();
        @Nullable
        private GlassBackdrop backdrop;
        private int lastThemeKey = -1;
        private float lastW = -1;
        private float lastH = -1;

        HeaderLiquidDrawable(View host) {
            this.hostRef = new WeakReference<>(host);
            fillPaint.setStyle(Paint.Style.FILL);
            sheenPaint.setStyle(Paint.Style.FILL);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(Dim.dp(1.25f));
            edgeLinePaint.setStyle(Paint.Style.STROKE);
            edgeLinePaint.setStrokeWidth(Dim.dp1);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                backdrop = new GlassBackdrop("LiquidTopBar", Dim.dp(20));
            }
            updateThemeState();
        }

        void forceInvalidateStyle() {
            lastThemeKey = -1;
            lastW = -1;
            updateThemeState();
        }

        void updateThemeState() {
            final boolean dark = Utils.isDarkModeEnabled();
            final int opacity = SeekBarPreference.clampToRange(Settings.NAVIGATION_BAR_GLASS_OPACITY);
            final int key = (dark ? 1 : 0) | (opacity << 1);
            if (key == lastThemeKey) {
                return;
            }
            lastThemeKey = key;
            final float opacityScale = Math.max(0.25f, opacity / 25f);
            final int baseBg = ThemeUtils.getAppBackgroundColor();
            if (dark) {
                final int obsidian = baseBg == Color.BLACK ? 0xFF0A0A0E : baseBg;
                int a = Math.min(235, Math.round(170 * opacityScale));
                fillPaint.setColor((obsidian & 0x00FFFFFF) | (a << 24));
                edgeLinePaint.setColor(0x28FFFFFF);
            } else {
                int a = Math.min(242, Math.round(196 * opacityScale));
                fillPaint.setColor((0xFFFFFF) | (a << 24));
                edgeLinePaint.setColor(0x18000000);
            }
            lastW = -1;
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            View host = hostRef.get();
            final int padTop = host != null ? Math.max(0, host.getPaddingTop()) : 0;
            final float marginH = Dim.dp(8);
            final float marginV = Dim.dp(4);
            cardRect.set(b.left + marginH, b.top + padTop + marginV, b.right - marginH, b.bottom - marginV);
            if (cardRect.width() <= 0 || cardRect.height() <= 0) {
                return;
            }
            final float radius = Math.min(Dim.dp(20), cardRect.height() * 0.45f);

            if (cardRect.width() != lastW || cardRect.height() != lastH) {
                lastW = cardRect.width();
                lastH = cardRect.height();
                clipPath.reset();
                clipPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW);
                final boolean dark = Utils.isDarkModeEnabled();
                sheenPaint.setShader(new LinearGradient(
                        0, cardRect.top, 0, cardRect.bottom,
                        dark ? 0x26FFFFFF : 0x66FFFFFF,
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP));
                rimPaint.setShader(new LinearGradient(
                        cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                        new int[]{
                                dark ? 0x7AFFFFFF : 0xF5FFFFFF,
                                dark ? 0x24FFFFFF : 0x55FFFFFF,
                                dark ? 0x1AFFFFFF : 0x28000000,
                                dark ? 0x58FFFFFF : 0xCCFFFFFF
                        },
                        new float[]{0f, 0.35f, 0.70f, 1f},
                        Shader.TileMode.CLAMP));
            }

            if (backdrop != null && host != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && canvas.isHardwareAccelerated() && !GlassBackdrop.isRecording()) {
                try {
                    List<View> sources = findBackdropSources(host);
                    if (!sources.isEmpty()) {
                        final int save = canvas.save();
                        canvas.clipPath(clipPath);
                        backdrop.drawCached(canvas, host, sources, ThemeUtils.getAppBackgroundColor());
                        canvas.restoreToCount(save);
                    }
                } catch (Throwable ignored) {
                }
            }

            canvas.drawRoundRect(cardRect, radius, radius, fillPaint);
            canvas.drawRoundRect(cardRect, radius, radius, sheenPaint);
            canvas.drawRoundRect(cardRect, radius, radius, rimPaint);
            canvas.drawRoundRect(cardRect, radius, radius, edgeLinePaint);
        }

        private static List<View> findBackdropSources(View host) {
            List<View> sources = new ArrayList<>();
            View current = host;
            ViewParent parent = current.getParent();
            int depth = 0;
            while (parent instanceof ViewGroup group && depth < 6) {
                for (int i = 0, count = group.getChildCount(); i < count; i++) {
                    View sibling = group.getChildAt(i);
                    if (sibling == current) {
                        break;
                    }
                    if (sibling.getVisibility() == View.VISIBLE
                            && sibling.getWidth() > 0 && sibling.getHeight() > 0) {
                        sources.add(sibling);
                    }
                }
                current = group;
                parent = current.getParent();
                depth++;
            }
            return sources;
        }

        @Override
        public void setAlpha(int alpha) {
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

    private static final class FilterBarGlassDrawable extends Drawable {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean lastDark;
        private boolean initialized;

        FilterBarGlassDrawable() {
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(Dim.dp1);
            updateThemeState();
        }

        void updateThemeState() {
            boolean dark = Utils.isDarkModeEnabled();
            if (initialized && dark == lastDark) {
                return;
            }
            initialized = true;
            lastDark = dark;
            bgPaint.setColor(dark ? 0x7A09090C : 0x99FFFFFF);
            linePaint.setColor(dark ? 0x22FFFFFF : 0x16000000);
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            canvas.drawRect(b, bgPaint);
            canvas.drawLine(b.left, b.bottom - 1f, b.right, b.bottom - 1f, linePaint);
        }

        @Override
        public void setAlpha(int alpha) {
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

    private static final class ChipPillDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean lastSelected;
        private boolean lastDark;
        private boolean initialized;

        ChipPillDrawable(boolean selected) {
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(Dim.dp1);
            updateColors(selected);
        }

        void updateColors(boolean selected) {
            boolean dark = Utils.isDarkModeEnabled();
            if (initialized && selected == lastSelected && dark == lastDark) {
                return;
            }
            initialized = true;
            lastSelected = selected;
            lastDark = dark;
            if (selected) {
                fillPaint.setColor(dark ? 0xE6FFFFFF : 0xEB111115);
                rimPaint.setColor(dark ? 0xFFFFFFFF : 0x33000000);
            } else {
                fillPaint.setColor(dark ? 0x2BFFFFFF : 0xB8FFFFFF);
                rimPaint.setColor(dark ? 0x42FFFFFF : 0x26000000);
            }
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            float padV = Dim.dp(2);
            rect.set(b.left, b.top + padV, b.right, b.bottom - padV);
            float r = rect.height() / 2f;
            canvas.drawRoundRect(rect, r, r, fillPaint);
            canvas.drawRoundRect(rect, r, r, rimPaint);
        }

        @Override
        public void setAlpha(int alpha) {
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
