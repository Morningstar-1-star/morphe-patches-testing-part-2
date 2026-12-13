/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * Displays a sleek, non-intrusive "Reactions" pill right below the active Watch video player
 * so users can jump straight to creator reaction videos without background network calls.
 */
public final class ReactionVideosTrigger {

    private static final String PILL_TAG = "morphe_reaction_videos_trigger";
    private static WeakReference<View> watchPlayerRef = new WeakReference<>(null);
    private static WeakReference<TextView> pillRef = new WeakReference<>(null);
    private static boolean observerAdded;

    private ReactionVideosTrigger() {
    }

    public static void onWatchPlayerAttached(@Nullable View playerView) {
        if (playerView == null) return;
        watchPlayerRef = new WeakReference<>(playerView);
        if (!observerAdded) {
            observerAdded = true;
            PlayerType.getOnChange().addObserver(type -> Utils.runOnMainThreadNowOrLater(ReactionVideosTrigger::syncVisibility));
        }
        Utils.runOnMainThreadNowOrLater(ReactionVideosTrigger::syncVisibility);
    }

    public static void syncVisibility() {
        try {
            Activity activity = Utils.getActivity();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            boolean show = Settings.SHOW_REACTION_VIDEOS.get()
                    && !ShortsPlayerState.isOpen()
                    && PlayerType.getCurrent() == PlayerType.WATCH_WHILE_MAXIMIZED
                    && !PlaylistPatch.isPlaylistShown();
            View decor = activity.getWindow().peekDecorView();
            if (!(decor instanceof ViewGroup root)) return;

            View existing = root.findViewWithTag(PILL_TAG);
            if (!show) {
                if (existing != null) existing.setVisibility(View.GONE);
                return;
            }

            TextView pill;
            if (existing instanceof TextView tv) {
                pill = tv;
            } else {
                pill = new TextView(activity);
                pill.setTag(PILL_TAG);
                pill.setText(str("morphe_reaction_videos_pill"));
                pill.setTextSize(12);
                pill.setTypeface(Typeface.DEFAULT_BOLD);
                pill.setPadding(Dim.dp12, Dim.dp6, Dim.dp12, Dim.dp6);
                pill.setElevation(Dim.dp6);
                pill.setOnClickListener(v -> ReactionVideosSheet.showForCurrentVideo(activity));
                root.addView(pill);
                pillRef = new WeakReference<>(pill);
            }

            boolean dark = Utils.isDarkModeEnabled();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(Dim.dp(18));
            bg.setColor(dark ? 0xE6141418 : 0xF0FFFFFF);
            bg.setStroke(Dim.dp1, dark ? 0x44FFFFFF : 0x28000000);
            pill.setBackground(bg);
            pill.setTextColor(dark ? Color.WHITE : 0xFF111111);

            View playerView = watchPlayerRef.get();
            int topMargin = Dim.pctHeight(33);
            if (playerView != null && playerView.isAttachedToWindow() && playerView.getHeight() > Dim.dp(80)) {
                int[] loc = new int[2];
                playerView.getLocationInWindow(loc);
                topMargin = Math.max(Dim.dp(64), loc[1] + playerView.getHeight() + Dim.dp6);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            lp.topMargin = topMargin;
            lp.rightMargin = Dim.dp12;
            pill.setLayoutParams(lp);
            pill.setVisibility(View.VISIBLE);
            pill.bringToFront();
        } catch (Exception ex) {
            Logger.printDebug(() -> "ReactionVideosTrigger syncVisibility failure: " + ex.getMessage());
        }
    }
}
