/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import android.app.Activity;
import android.app.Application;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;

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
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * Software Night Mode dimmer overlay for comfortable late-night viewing.
 * <p>
 * Never dims Picture-in-Picture windows and removes the overlay view synchronously on disable
 * so PiP and backgrounded activities can never get stuck dimmed after toggling Night Mode.
 */
public final class NightModeOverlay {

    private static final String SCRIM_TAG = "morphe_night_mode_scrim";

    /**
     * Maximum dimming alpha allowed when HDR playback is active so highlights are not crushed.
     */
    private static final int MAX_HDR_INTENSITY_PERCENT = 70;

    private static final Map<Activity, WeakReference<View>> SCRIMS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Activity, Boolean> TRACKED_ACTIVITIES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private static volatile WeakReference<View> watchPlayerRef = new WeakReference<>(null);
    private static volatile boolean lifecycleRegistered;
    private static volatile boolean prefsRegistered;
    private static volatile boolean playerObserverRegistered;

    private static final View.OnLayoutChangeListener PLAYER_LAYOUT_LISTENER =
            (v, l, t, r, b, ol, ot, or_, ob) -> {
                if (l != ol || t != ot || r != or_ || b != ob) {
                    if (Settings.NIGHT_MODE.get() || !SCRIMS.isEmpty()) {
                        refreshAll();
                    }
                }
            };

    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_LISTENER =
            (prefs, key) -> {
                if (Settings.NIGHT_MODE.key.equals(key)
                        || Settings.NIGHT_MODE_INTENSITY.key.equals(key)
                        || Settings.NIGHT_MODE_WARM.key.equals(key)
                        || Settings.NIGHT_MODE_WARMTH.key.equals(key)
                        || Settings.NIGHT_MODE_PLAYER_ONLY.key.equals(key)
                        || Settings.NIGHT_MODE_COLOR_FILTER.key.equals(key)) {
                    refreshAll();
                }
            };

    public enum ColorFilterPreset {
        NORMAL,
        WARM_AMOLED,
        COOL,
        CINEMA,
        VIVID,
        MONO,
        SEPIA
    }

    private NightModeOverlay() {
    }

    /**
     * Attaches and updates the night-mode dimmer overlay on the given activity.
     */
    public static void attach(@Nullable Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            currentActivity = new WeakReference<>(activity);
            TRACKED_ACTIVITIES.put(activity, Boolean.TRUE);
            ensureObserversRegistered(activity);
            if (!Settings.NIGHT_MODE.get() && SCRIMS.isEmpty()) {
                return;
            }
            applyToActivity(activity);
        } catch (Exception ex) {
            Logger.printException(() -> "NightModeOverlay attach failure", ex);
        }
    }

    /**
     * Tracks the watch player viewport so Night Mode scopes exclusively to video playback
     * when {@link Settings#NIGHT_MODE_PLAYER_ONLY} is active.
     */
    public static void onWatchPlayerAttached(@Nullable View playerView) {
        if (playerView == null) {
            return;
        }
        try {
            View previous = watchPlayerRef.get();
            if (previous != null && previous != playerView) {
                previous.removeOnLayoutChangeListener(PLAYER_LAYOUT_LISTENER);
            }
            watchPlayerRef = new WeakReference<>(playerView);
            playerView.removeOnLayoutChangeListener(PLAYER_LAYOUT_LISTENER);
            playerView.addOnLayoutChangeListener(PLAYER_LAYOUT_LISTENER);
            ensurePlayerObserver();
            if (Settings.NIGHT_MODE.get() || !SCRIMS.isEmpty()) {
                refreshAll();
            }
        } catch (Exception ex) {
            Logger.printException(() -> "NightModeOverlay watch player attach failure", ex);
        }
    }

    /**
     * Re-evaluates night-mode dimmer state across all tracked activities immediately on the main thread.
     */
    public static void refreshAll() {
        Utils.runOnMainThreadNowOrLater(() -> {
            List<Activity> targets = new ArrayList<>();
            Activity active = currentActivity.get();
            if (active != null && !active.isFinishing() && !active.isDestroyed()) {
                targets.add(active);
            }
            synchronized (TRACKED_ACTIVITIES) {
                for (Activity a : TRACKED_ACTIVITIES.keySet()) {
                    if (a != null && !a.isFinishing() && !a.isDestroyed() && !targets.contains(a)) {
                        targets.add(a);
                    }
                }
            }
            synchronized (SCRIMS) {
                for (Activity a : SCRIMS.keySet()) {
                    if (a != null && !a.isFinishing() && !a.isDestroyed() && !targets.contains(a)) {
                        targets.add(a);
                    }
                }
            }
            for (Activity activity : targets) {
                applyToActivity(activity);
            }
        });
    }

    /**
     * Computes the ARGB scrim overlay color.
     * Always uses pure black (#000000) RGB so AMOLED black pixels remain 100% turned off;
     * warm colour temperature and colour filters are applied multiplicatively to the player layer.
     */
    public static int computeScrimColor(int intensityPercent, boolean warm, int warmthPercent, boolean hdrActive) {
        int clampedIntensity = Math.max(5, Math.min(85, intensityPercent));
        if (hdrActive && clampedIntensity > MAX_HDR_INTENSITY_PERCENT) {
            clampedIntensity = MAX_HDR_INTENSITY_PERCENT;
        }
        final int alpha = Math.round(clampedIntensity * 255f / 100f);
        return alpha << 24;
    }

    private static void updatePlayerColorFilter(boolean show, boolean warm, int warmthPercent) {
        View playerView = watchPlayerRef.get();
        if (playerView == null) {
            return;
        }
        ColorFilterPreset preset = getColorFilterPreset();
        if (!show || (!warm && preset == ColorFilterPreset.NORMAL)) {
            if (playerView.getLayerType() != View.LAYER_TYPE_NONE) {
                playerView.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            return;
        }

        ColorMatrix matrix = new ColorMatrix();
        switch (preset) {
            case COOL -> matrix.setScale(0.86f, 0.96f, 1.08f, 1f);
            case CINEMA -> {
                matrix.setSaturation(1.12f);
                ColorMatrix warmTint = new ColorMatrix();
                warmTint.setScale(1.04f, 0.98f, 0.88f, 1f);
                matrix.postConcat(warmTint);
            }
            case VIVID -> matrix.setSaturation(1.35f);
            case MONO -> matrix.setSaturation(0f);
            case SEPIA -> {
                matrix.setSaturation(0f);
                ColorMatrix sepia = new ColorMatrix();
                sepia.setScale(1.0f, 0.92f, 0.76f, 1f);
                matrix.postConcat(sepia);
            }
            case WARM_AMOLED, NORMAL -> {
            }
        }
        if (warm || preset == ColorFilterPreset.WARM_AMOLED) {
            final int clampedWarmth = Math.max(10, Math.min(100, warmthPercent));
            final float t = clampedWarmth / 100f;
            ColorMatrix warmMatrix = new ColorMatrix();
            // Pure multiplicative RGB scaling keeps #000000 AMOLED pixels strictly #000000.
            warmMatrix.setScale(1.0f, 1.0f - (0.20f * t), 1.0f - (0.48f * t), 1f);
            matrix.postConcat(warmMatrix);
        }

        Paint paint = new Paint();
        paint.setColorFilter(new ColorMatrixColorFilter(matrix));
        playerView.setLayerType(View.LAYER_TYPE_HARDWARE, paint);
    }

    private static ColorFilterPreset getColorFilterPreset() {
        try {
            return Settings.NIGHT_MODE_COLOR_FILTER.get();
        } catch (Exception ignored) {
            return ColorFilterPreset.NORMAL;
        }
    }

    /**
     * Determines whether Night Mode should visibly render for the current playback/scoping state.
     */
    public static boolean shouldShowForState(boolean enabled, boolean playerOnly, boolean activePlayerViewport) {
        if (!enabled) {
            return false;
        }
        return !playerOnly || activePlayerViewport;
    }

    private static boolean isInPictureInPicture(Activity activity, PlayerType playerType) {
        if (playerType == PlayerType.WATCH_WHILE_PICTURE_IN_PICTURE) {
            return true;
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode();
    }

    private static void ensureObserversRegistered(Activity activity) {
        if (!prefsRegistered && Setting.preferences != null && Setting.preferences.preferences != null) {
            prefsRegistered = true;
            Setting.preferences.preferences.registerOnSharedPreferenceChangeListener(PREFS_LISTENER);
        }
        ensurePlayerObserver();
        if (lifecycleRegistered) {
            return;
        }
        Application app = activity.getApplication();
        if (app == null) {
            return;
        }
        lifecycleRegistered = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity a, @Nullable Bundle savedInstanceState) {
                TRACKED_ACTIVITIES.put(a, Boolean.TRUE);
            }

            @Override
            public void onActivityStarted(@NonNull Activity a) {
                currentActivity = new WeakReference<>(a);
                TRACKED_ACTIVITIES.put(a, Boolean.TRUE);
                if (Settings.NIGHT_MODE.get() || !SCRIMS.isEmpty()) {
                    applyToActivity(a);
                }
            }

            @Override
            public void onActivityResumed(@NonNull Activity a) {
                currentActivity = new WeakReference<>(a);
                TRACKED_ACTIVITIES.put(a, Boolean.TRUE);
                if (Settings.NIGHT_MODE.get() || !SCRIMS.isEmpty()) {
                    applyToActivity(a);
                }
            }

            @Override
            public void onActivityPaused(@NonNull Activity a) {
                // Entering PiP triggers onActivityPaused before or alongside PiP window resize;
                // immediately strip any scrim so the PiP video never stays dimmed.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && a.isInPictureInPictureMode()) {
                    applyToActivity(a);
                } else if (!Settings.NIGHT_MODE.get() && SCRIMS.containsKey(a)) {
                    applyToActivity(a);
                }
            }

            @Override
            public void onActivityStopped(@NonNull Activity a) {
                if (!Settings.NIGHT_MODE.get() && SCRIMS.containsKey(a)) {
                    applyToActivity(a);
                }
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity a) {
                SCRIMS.remove(a);
                TRACKED_ACTIVITIES.remove(a);
            }
        });
    }

    private static void ensurePlayerObserver() {
        if (playerObserverRegistered) {
            return;
        }
        playerObserverRegistered = true;
        PlayerType.getOnChange().addObserver(type -> {
            if (Settings.NIGHT_MODE.get() || !SCRIMS.isEmpty()) {
                refreshAll();
            }
        });
    }

    private static void applyToActivity(@Nullable Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Utils.runOnMainThreadNowOrLater(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            View rawDecor = window.peekDecorView();
            if (rawDecor instanceof ViewGroup decor) {
                // Execute synchronously on main thread — decor.post() can stall on paused/PiP activities.
                applyToDecor(activity, decor);
                return;
            }
            if (!Settings.NIGHT_MODE.get()) {
                SCRIMS.remove(activity);
            }
            // Do not call window.getDecorView() before super.onCreate() finishes;
            // ActivityLifecycleCallbacks.onActivityStarted will attach once the decor exists.
        });
    }

    private static void applyToDecor(Activity activity, ViewGroup decor) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        final boolean enabled = Settings.NIGHT_MODE.get();
        final boolean playerOnly = Settings.NIGHT_MODE_PLAYER_ONLY.get();
        final PlayerType playerType = PlayerType.getCurrent();
        final boolean inPip = isInPictureInPicture(activity, playerType);
        final boolean isFullscreen = playerType == PlayerType.WATCH_WHILE_FULLSCREEN;
        final boolean activePlayer = !inPip
                && (playerType.isMaximizedOrFullscreen() || ShortsPlayerState.isOpen());
        final boolean show = !inPip && shouldShowForState(enabled, playerOnly, activePlayer);

        View scrim = decor.findViewWithTag(SCRIM_TAG);
        final boolean warm = Settings.NIGHT_MODE_WARM.get();
        final int warmth = SeekBarPreference.clampToRange(Settings.NIGHT_MODE_WARMTH);
        updatePlayerColorFilter(show, warm, warmth);
        if (!show) {
            if (scrim != null) {
                scrim.setVisibility(View.GONE);
                if (scrim.getParent() instanceof ViewGroup parent) {
                    parent.removeView(scrim);
                }
                decor.invalidate();
            }
            SCRIMS.remove(activity);
            return;
        }

        if (scrim == null) {
            scrim = new View(activity);
            scrim.setTag(SCRIM_TAG);
            scrim.setClickable(false);
            scrim.setFocusable(false);
            scrim.setFocusableInTouchMode(false);
            scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                scrim.setAccessibilityHeading(false);
            }
            scrim.setTranslationZ(9999f);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            decor.addView(scrim, lp);
        }

        updateScrimBounds(scrim, decor, playerOnly, isFullscreen);

        final Window window = activity.getWindow();
        final boolean hdrWindow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && window != null
                && window.getColorMode() == ActivityInfo.COLOR_MODE_HDR;

        final int percent = SeekBarPreference.clampToRange(Settings.NIGHT_MODE_INTENSITY);
        final int scrimColor = computeScrimColor(percent, warm, warmth, hdrWindow);

        scrim.setBackgroundColor(scrimColor);
        scrim.setVisibility(View.VISIBLE);
        scrim.bringToFront();
        SCRIMS.put(activity, new WeakReference<>(scrim));
    }

    private static void updateScrimBounds(View scrim, ViewGroup decor, boolean playerOnly, boolean isFullscreen) {
        ViewGroup.LayoutParams rawLp = scrim.getLayoutParams();
        FrameLayout.LayoutParams lp = rawLp instanceof FrameLayout.LayoutParams existing
                ? existing
                : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);

        View playerView = watchPlayerRef.get();
        if (playerOnly && !isFullscreen && !ShortsPlayerState.isOpen()
                && playerView != null && playerView.isAttachedToWindow()
                && playerView.getWidth() > 0 && playerView.getHeight() > 0) {
            int[] playerLoc = new int[2];
            int[] decorLoc = new int[2];
            playerView.getLocationInWindow(playerLoc);
            decor.getLocationInWindow(decorLoc);

            final int w = playerView.getWidth();
            final int h = playerView.getHeight();
            final int left = Math.max(0, playerLoc[0] - decorLoc[0]);
            final int top = Math.max(0, playerLoc[1] - decorLoc[1]);
            if (lp.width != w || lp.height != h || lp.leftMargin != left || lp.topMargin != top) {
                lp.width = w;
                lp.height = h;
                lp.leftMargin = left;
                lp.topMargin = top;
                scrim.setLayoutParams(lp);
            }
            return;
        }

        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.height != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.leftMargin != 0 || lp.topMargin != 0) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.leftMargin = 0;
            lp.topMargin = 0;
            scrim.setLayoutParams(lp);
        }
    }
}
