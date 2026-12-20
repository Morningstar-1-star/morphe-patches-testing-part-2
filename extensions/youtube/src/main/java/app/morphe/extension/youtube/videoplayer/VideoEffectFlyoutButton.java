/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/5137
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.videoplayer;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.VideoEffectDialog;
import app.morphe.extension.shared.settings.BooleanSetting;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.patches.LoadVideoPatch;
import app.morphe.extension.youtube.patches.NightModeOverlay;
import app.morphe.extension.youtube.patches.ReactionVideosSheet;
import app.morphe.extension.youtube.patches.utils.FlyoutUtils;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PipDismissHelper;

@SuppressWarnings("unused")
public class VideoEffectFlyoutButton {

    /**
     * Adds a menu item to the player settings flyout menu.
     */
    public static int addFlyoutButton(Object flyoutPanel, int nextButtonIndex, boolean isTopFlyout) {
        if (Settings.VIDEO_EFFECT_FLYOUT_BUTTON.get() && isTopFlyout) {
            nextButtonIndex = FlyoutUtils.addFlyoutButton(
                    flyoutPanel,
                    ResourceUtils.getDrawable("morphe_ic_video_effect"),
                    str("morphe_video_effect_title"),
                    v -> {
                        FlyoutUtils.dismissFlyout();
                        showDialog(v.getContext());
                    },
                    nextButtonIndex
            );
        }
        return nextButtonIndex;
    }

    private static void showDialog(Context context) {
        try {
            final SheetBottomDialog.SlideDialog[] holder = new SheetBottomDialog.SlideDialog[1];
            SheetBottomDialog.SlideDialog dialog = VideoEffectDialog.create(
                    context,
                    effectDialog -> {
                        effectDialog.dismiss();
                        LoadVideoPatch.initializeReloadVideo();
                    },
                    container -> populateNightModeControls(context, container, () -> {
                        if (holder[0] != null) holder[0].dismiss();
                    })
            );
            holder[0] = dialog;
            PipDismissHelper.dismissOnPip(dialog);
            dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "showDialog failure", ex);
        }
    }

    private static void populateNightModeControls(Context context, LinearLayout root, Runnable dismissSheet) {
        final int fg = ThemeUtils.getAppForegroundColor();
        final boolean dark = Utils.isDarkModeEnabled();

        View divider = new View(context);
        divider.setBackgroundColor(dark ? 0x26FFFFFF : 0x1F000000);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Dim.dp1);
        divLp.setMargins(0, Dim.dp12, 0, Dim.dp12);
        root.addView(divider, divLp);

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Dim.dp12, Dim.dp12, Dim.dp12, Dim.dp12);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(Dim.dp12);
        cardBg.setColor(dark ? 0x1AFFFFFF : 0x0D000000);
        cardBg.setStroke(Dim.dp1, dark ? 0x30FFFFFF : 0x1F000000);
        card.setBackground(cardBg);

        TextView header = new TextView(context);
        header.setText(str("morphe_night_mode_screen_title"));
        header.setTextColor(fg);
        header.setTextSize(15);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(header);

        card.addView(createSwitchRow(context, str("morphe_night_mode_title"), Settings.NIGHT_MODE, fg,
                NightModeOverlay::refreshAll));

        card.addView(SheetBottomDialog.createSliderRow(
                context, str("morphe_night_mode_intensity_title"), Settings.NIGHT_MODE_INTENSITY, fg,
                val -> {
                    Settings.NIGHT_MODE_INTENSITY.save(val);
                    NightModeOverlay.refreshAll();
                }));

        card.addView(createSwitchRow(context, str("morphe_night_mode_warm_title"), Settings.NIGHT_MODE_WARM, fg,
                NightModeOverlay::refreshAll));

        card.addView(SheetBottomDialog.createSliderRow(
                context, str("morphe_night_mode_warmth_title"), Settings.NIGHT_MODE_WARMTH, fg,
                val -> {
                    Settings.NIGHT_MODE_WARMTH.save(val);
                    NightModeOverlay.refreshAll();
                }));

        card.addView(createSwitchRow(context, str("morphe_night_mode_player_only_title"), Settings.NIGHT_MODE_PLAYER_ONLY, fg,
                NightModeOverlay::refreshAll));

        card.addView(createColorFilterRow(context, fg, dark));

        root.addView(card);

        if (Settings.SHOW_REACTION_VIDEOS.get()) {
            Activity activity = context instanceof Activity a ? a : Utils.getActivity();
            if (activity != null) {
                TextView reactionsBtn = new TextView(context);
                reactionsBtn.setText(str("morphe_reaction_videos_title") + " ▸");
                reactionsBtn.setTextColor(dark ? Color.WHITE : Color.BLACK);
                reactionsBtn.setTextSize(14);
                reactionsBtn.setTypeface(Typeface.DEFAULT_BOLD);
                reactionsBtn.setGravity(Gravity.CENTER);
                reactionsBtn.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp10);
                GradientDrawable btnBg = new GradientDrawable();
                btnBg.setCornerRadius(Dim.dp10);
                btnBg.setColor(dark ? 0x24FFFFFF : 0x14000000);
                btnBg.setStroke(Dim.dp1, dark ? 0x40FFFFFF : 0x26000000);
                reactionsBtn.setBackground(btnBg);
                LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                btnLp.topMargin = Dim.dp10;
                reactionsBtn.setLayoutParams(btnLp);
                reactionsBtn.setOnClickListener(v -> {
                    dismissSheet.run();
                    ReactionVideosSheet.showForCurrentVideo(activity);
                });
                root.addView(reactionsBtn);
            }
        }
    }

    private static View createSwitchRow(Context context, String label, BooleanSetting setting,
                                        int fgColor, Runnable onChange) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Dim.dp10;
        row.setLayoutParams(rowLp);

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(fgColor);
        tv.setTextSize(14);
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(context);
        toggle.setChecked(setting.get());
        toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            setting.save(isChecked);
            onChange.run();
        });
        row.addView(toggle);

        row.setOnClickListener(v -> toggle.toggle());
        return row;
    }

    private static View createColorFilterRow(Context context, int fg, boolean dark) {
        LinearLayout section = new LinearLayout(context);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(0, Dim.dp(8), 0, Dim.dp(2));

        TextView label = new TextView(context);
        label.setText("Colour filter");
        label.setTextColor(fg);
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        section.addView(label);

        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(context);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Dim.dp(6), 0, 0);

        NightModeOverlay.ColorFilterPreset[] presets = NightModeOverlay.ColorFilterPreset.values();
        String[] labels = {"Normal", "Warm AMOLED", "Cool", "Cinema", "Vivid", "Mono", "Sepia"};
        TextView[] pills = new TextView[presets.length];
        for (int i = 0; i < presets.length; i++) {
            final NightModeOverlay.ColorFilterPreset preset = presets[i];
            TextView pill = new TextView(context);
            pill.setText(labels[i]);
            pill.setTextSize(12);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setPadding(Dim.dp(10), Dim.dp(5), Dim.dp(10), Dim.dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Dim.dp(6);
            pill.setLayoutParams(lp);
            pills[i] = pill;
            pill.setOnClickListener(v -> {
                Settings.NIGHT_MODE_COLOR_FILTER.save(preset);
                if (preset != NightModeOverlay.ColorFilterPreset.NORMAL && !Settings.NIGHT_MODE.get()) {
                    Settings.NIGHT_MODE.save(true);
                }
                NightModeOverlay.refreshAll();
                updateColorFilterPills(pills, presets, dark);
            });
            row.addView(pill);
        }
        updateColorFilterPills(pills, presets, dark);
        hsv.addView(row);
        section.addView(hsv);
        return section;
    }

    private static void updateColorFilterPills(
            TextView[] pills, NightModeOverlay.ColorFilterPreset[] presets, boolean dark) {
        NightModeOverlay.ColorFilterPreset active = Settings.NIGHT_MODE_COLOR_FILTER.get();
        for (int i = 0; i < pills.length; i++) {
            boolean selected = presets[i] == active;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(Dim.dp(14));
            bg.setColor(selected ? (dark ? 0xFFFFFFFF : 0xFF111111) : (dark ? 0x24FFFFFF : 0x14000000));
            pills[i].setBackground(bg);
            pills[i].setTextColor(selected ? (dark ? 0xFF111111 : 0xFFFFFFFF) : (dark ? 0xFFEAEAEA : 0xFF222222));
        }
    }
}
