/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import android.app.Activity;
import android.app.Application;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.Setting;
import app.morphe.extension.shared.settings.preference.SeekBarPreference;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Pass-through screen dimmer overlay ("Night Mode") that lowers brightness below
 * the system minimum slider without interrupting touch, focus, or playback.
 */
@SuppressWarnings("unused")
public final class NightModeOverlay {

    private static final String SCRIM_TAG = "morphe_night_mode_scrim";
    private static final int WARM_TINT_RGB = 0x261200;

    private static final Map<Activity, WeakReference<View>> SCRIMS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private static volatile boolean lifecycleRegistered;
    private static volatile boolean prefsRegistered;
    @SuppressWarnings("FieldCanBeLocal")
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREFS_LISTENER =
            (prefs, key) -> {
                if (Settings.NIGHT_MODE.key.equals(key)
                        || Settings.NIGHT_MODE_INTENSITY.key.equals(key)
                        || Settings.NIGHT_MODE_WARM.key.equals(key)) {
                    refreshAll();
                }
            };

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
            ensureLifecycleRegistered(activity);
            if (!Settings.NIGHT_MODE.get() && SCRIMS.isEmpty()) {
                return;
            }
            applyToActivity(activity);
        } catch (Exception ex) {
            Logger.printException(() -> "NightModeOverlay attach failure", ex);
        }
    }

    /**
     * Re-evaluates night-mode dimmer state across all tracked activities.
     */
    public static void refreshAll() {
        Utils.runOnMainThreadNowOrLater(() -> {
            Activity active = currentActivity.get();
            synchronized (SCRIMS) {
                if (active != null && !active.isFinishing() && !active.isDestroyed()
                        && !SCRIMS.containsKey(active) && Settings.NIGHT_MODE.get()) {
                    applyToActivity(active);
                }
                for (Activity activity : SCRIMS.keySet()) {
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                        applyToActivity(activity);
                    }
                }
            }
        });
    }

    private static void ensureLifecycleRegistered(Activity activity) {
        if (!prefsRegistered && Setting.preferences != null && Setting.preferences.preferences != null) {
            prefsRegistered = true;
            Setting.preferences.preferences.registerOnSharedPreferenceChangeListener(PREFS_LISTENER);
        }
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
            }

            @Override
            public void onActivityStarted(@NonNull Activity a) {
                applyToActivity(a);
            }

            @Override
            public void onActivityResumed(@NonNull Activity a) {
                applyToActivity(a);
            }

            @Override
            public void onActivityPaused(@NonNull Activity a) {
            }

            @Override
            public void onActivityStopped(@NonNull Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity a) {
                SCRIMS.remove(a);
            }
        });
    }

    private static void applyToActivity(@Nullable Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        View rawDecor = window.peekDecorView();
        if (!(rawDecor instanceof ViewGroup decor)) {
            View fallbackDecor = window.getDecorView();
            if (fallbackDecor instanceof ViewGroup fallbackGroup) {
                fallbackGroup.post(() -> applyToDecor(activity, fallbackGroup));
            }
            return;
        }
        decor.post(() -> applyToDecor(activity, decor));
    }

    private static void applyToDecor(Activity activity, ViewGroup decor) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        final boolean enabled = Settings.NIGHT_MODE.get();
        View scrim = decor.findViewWithTag(SCRIM_TAG);

        if (!enabled) {
            if (scrim != null) {
                scrim.setVisibility(View.GONE);
            }
            SCRIMS.put(activity, new WeakReference<>(scrim));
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

        final int percent = SeekBarPreference.clampToRange(Settings.NIGHT_MODE_INTENSITY);
        final int alpha = Math.round(percent * 255f / 100f);
        final int rgb = Settings.NIGHT_MODE_WARM.get() ? WARM_TINT_RGB : Color.BLACK;
        final int scrimColor = (alpha << 24) | (rgb & 0x00FFFFFF);

        scrim.setBackgroundColor(scrimColor);
        scrim.setVisibility(View.VISIBLE);
        scrim.bringToFront();
        SCRIMS.put(activity, new WeakReference<>(scrim));
    }
}
