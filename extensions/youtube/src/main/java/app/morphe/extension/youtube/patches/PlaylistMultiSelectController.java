/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.Pair;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.facebook.litho.ComponentHost;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase;
import app.morphe.extension.youtube.patches.utils.FeedVideoCardsPatch;
import app.morphe.extension.youtube.patches.utils.requests.EditPlaylistRequest;
import app.morphe.extension.youtube.patches.utils.requests.GetPlaylistItemsRequest;
import app.morphe.extension.youtube.patches.utils.requests.GetPlaylistsRequest;

/**
 * Provides multi-select checkbox mode on native Watch Later and Playlist screens.
 * Users can long-press any playlist video to tick multiple items (including 100+),
 * save all selected items to another playlist, or batch-delete them in one go.
 */
public final class PlaylistMultiSelectController {

    private static final String BAR_TAG = "morphe_playlist_multiselect_bar";

    private static volatile boolean active;
    @Nullable
    private static volatile String activePlaylistId;
    private static final Set<String> SELECTED_IDS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Map<ComponentHost, String> HOST_VIDEOS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ComponentHost, CheckboxOverlayDrawable> HOST_BADGES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static WeakReference<TextView> countLabelRef = new WeakReference<>(null);
    private static WeakReference<TextView> deleteBtnRef = new WeakReference<>(null);
    private static WeakReference<LinearLayout> barRef = new WeakReference<>(null);

    private PlaylistMultiSelectController() {
    }

    public static boolean isActive() {
        return active;
    }

    public static void clearIfPlaylistExited() {
        if (active) {
            exit();
        }
    }

    public static void onRowLongPressed(ComponentHost host, @Nullable String playlistId, @Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_playlist_tags_empty"));
            return;
        }
        activePlaylistId = playlistId;
        if (!active) {
            active = true;
            SELECTED_IDS.clear();
        }
        toggleSelection(host, videoId);
        ensureActionBarVisible(host.getContext());
        refreshAllVisibleBadges();
    }

    public static void onRowTapped(ComponentHost host, @Nullable String videoId) {
        if (!active || videoId == null || videoId.isEmpty()) {
            return;
        }
        toggleSelection(host, videoId);
        refreshAllVisibleBadges();
    }

    public static void syncCardOverlay(@Nullable ComponentHost host, @Nullable String videoId) {
        if (host == null) return;
        // Restore recycled ViewHolder visibility if this host was previously collapsed by swipe-delete
        // and is now bound to a different non-removed video.
        if (host.getVisibility() == View.GONE && (videoId == null
                || !PlaylistOptimisticRemover.isOptimisticallyRemoved(PlaylistPatch.getActivePlaylistId(), videoId))) {
            host.setVisibility(View.VISIBLE);
            host.setTranslationX(0f);
            host.setAlpha(1f);
        }
        if (!active || videoId == null || videoId.isEmpty() || !PlaylistPatch.isPlaylistShown()) {
            removeBadgeOverlay(host);
            HOST_VIDEOS.remove(host);
            return;
        }
        HOST_VIDEOS.put(host, videoId);
        attachOrUpdateBadge(host, SELECTED_IDS.contains(videoId));
    }

    public static void exit() {
        active = false;
        SELECTED_IDS.clear();
        Utils.runOnMainThreadNowOrLater(() -> {
            List<ComponentHost> hosts;
            synchronized (HOST_VIDEOS) {
                hosts = new ArrayList<>(HOST_VIDEOS.keySet());
                HOST_VIDEOS.clear();
            }
            for (ComponentHost host : hosts) {
                if (host != null) {
                    removeBadgeOverlay(host);
                }
            }
            LinearLayout bar = barRef.get();
            if (bar != null && bar.getParent() instanceof ViewGroup parent) {
                parent.removeView(bar);
            }
            barRef.clear();
            countLabelRef.clear();
            deleteBtnRef.clear();
        });
    }

    private static void toggleSelection(ComponentHost host, String videoId) {
        synchronized (SELECTED_IDS) {
            if (!SELECTED_IDS.add(videoId)) {
                SELECTED_IDS.remove(videoId);
            }
        }
        HOST_VIDEOS.put(host, videoId);
        attachOrUpdateBadge(host, SELECTED_IDS.contains(videoId));
        updateActionBarCounts();
    }

    private static void removeBadgeOverlay(ComponentHost host) {
        CheckboxOverlayDrawable existing = HOST_BADGES.remove(host);
        if (existing != null) {
            try {
                host.getOverlay().remove(existing);
                host.invalidate();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Draws the selection checkbox via {@link View#getOverlay()} instead of {@code host.addView(...)},
     * because Litho's {@link ComponentHost#addView} unconditionally throws {@link UnsupportedOperationException}.
     */
    private static void attachOrUpdateBadge(ComponentHost host, boolean checked) {
        if (!host.isAttachedToWindow()) {
            return;
        }
        int size = Dim.dp(24);
        int left = Dim.dp(6);
        int top = Dim.dp(6);
        CheckboxOverlayDrawable badge = HOST_BADGES.get(host);
        if (badge == null) {
            badge = new CheckboxOverlayDrawable();
            HOST_BADGES.put(host, badge);
            host.getOverlay().add(badge);
        }
        badge.setBounds(left, top, left + size, top + size);
        badge.setChecked(checked);
        host.invalidate();
    }

    private static final class CheckboxOverlayDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean checked;

        CheckboxOverlayDrawable() {
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(Dim.dp(2));
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextSize(Dim.dp(13));
        }

        void setChecked(boolean checked) {
            this.checked = checked;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) / 2f - strokePaint.getStrokeWidth() / 2f;
            if (checked) {
                fillPaint.setColor(ThemeUtils.getOkButtonBackgroundColor());
                strokePaint.setColor(Color.WHITE);
                textPaint.setColor(ThemeUtils.getOkButtonTextColor());
            } else {
                fillPaint.setColor(0x99000000);
                strokePaint.setColor(0xCCFFFFFF);
            }
            canvas.drawCircle(cx, cy, r, fillPaint);
            canvas.drawCircle(cx, cy, r, strokePaint);
            if (checked) {
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float textY = cy - (fm.ascent + fm.descent) / 2f;
                canvas.drawText("✓", cx, textY, textPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            textPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            textPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static void refreshAllVisibleBadges() {
        List<Pair<ComponentHost, String>> entries;
        synchronized (HOST_VIDEOS) {
            entries = new ArrayList<>(HOST_VIDEOS.size());
            for (Map.Entry<ComponentHost, String> e : HOST_VIDEOS.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    entries.add(new Pair<>(e.getKey(), e.getValue()));
                }
            }
        }
        for (Pair<ComponentHost, String> p : entries) {
            attachOrUpdateBadge(p.first, SELECTED_IDS.contains(p.second));
        }
        updateActionBarCounts();
    }

    private static void ensureActionBarVisible(Context callerContext) {
        LinearLayout existing = barRef.get();
        if (existing != null && existing.isAttachedToWindow()) {
            updateActionBarCounts();
            return;
        }
        Activity activity = Utils.getActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return;
        }
        View old = root.findViewWithTag(BAR_TAG);
        if (old != null && old.getParent() instanceof ViewGroup p) {
            p.removeView(old);
        }

        LinearLayout bar = new LinearLayout(activity);
        bar.setTag(BAR_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp10);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dim.dp(22));
        boolean dark = Utils.isDarkModeEnabled();
        bg.setColor(dark ? 0xEE121215 : 0xF2FAFAFC);
        bg.setStroke(Dim.dp(1), dark ? 0x38FFFFFF : 0x26000000);
        bar.setBackground(bg);
        bar.setElevation(Dim.dp(10));

        TextView countLabel = new TextView(activity);
        countLabel.setTextSize(13);
        countLabel.setTypeface(Typeface.DEFAULT_BOLD);
        countLabel.setTextColor(ThemeUtils.getDialogTitleColor());
        countLabel.setSingleLine(true);
        bar.addView(countLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        countLabelRef = new WeakReference<>(countLabel);

        TextView selectVisibleBtn = createBarButton(activity, str("morphe_multiselect_select_visible"), false);
        selectVisibleBtn.setOnClickListener(v -> selectAllVisible());
        bar.addView(selectVisibleBtn, marginRight(Dim.dp6));

        TextView saveBtn = createBarButton(activity, str("morphe_multiselect_save_to_playlist"), true);
        saveBtn.setOnClickListener(v -> openSaveTargetPicker(activity));
        bar.addView(saveBtn, marginRight(Dim.dp6));

        TextView delBtn = createBarButton(activity, str("morphe_multiselect_delete_selected"), false);
        delBtn.setOnClickListener(v -> confirmBatchDelete(activity));
        bar.addView(delBtn, marginRight(Dim.dp6));
        deleteBtnRef = new WeakReference<>(delBtn);

        TextView doneBtn = createBarButton(activity, "✕", false);
        doneBtn.setOnClickListener(v -> exit());
        bar.addView(doneBtn);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = Dim.dp12;
        lp.rightMargin = Dim.dp12;
        lp.bottomMargin = Dim.dp(68);
        root.addView(bar, lp);
        barRef = new WeakReference<>(bar);
        updateActionBarCounts();
    }

    private static void selectAllVisible() {
        List<String> visible = FeedVideoCardsPatch.getVisibleVideoIds();
        synchronized (HOST_VIDEOS) {
            for (String v : HOST_VIDEOS.values()) {
                if (v != null && !v.isEmpty()) visible.add(v);
            }
        }
        synchronized (SELECTED_IDS) {
            SELECTED_IDS.addAll(visible);
        }
        refreshAllVisibleBadges();
    }

    private static void updateActionBarCounts() {
        int count = SELECTED_IDS.size();
        TextView countLabel = countLabelRef.get();
        if (countLabel != null) {
            countLabel.setText(str("morphe_multiselect_count", String.valueOf(count)));
        }
        TextView delBtn = deleteBtnRef.get();
        if (delBtn != null) {
            delBtn.setText(count > 0
                    ? str("morphe_multiselect_delete_n", String.valueOf(count))
                    : str("morphe_multiselect_delete_selected"));
        }
    }

    private static void openSaveTargetPicker(Activity activity) {
        if (SELECTED_IDS.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_multiselect_none_selected"));
            return;
        }
        if (AuthUtils.isNotLoggedIn()) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_auth"));
            return;
        }
        final List<String> selectedSnapshot;
        synchronized (SELECTED_IDS) {
            selectedSnapshot = new ArrayList<>(SELECTED_IDS);
        }
        final Map<String, String> headers = AuthUtils.getRequestHeader();
        Utils.runOnBackgroundThread(() -> {
            List<Pair<String, String>> playlists = null;
            try {
                playlists = GetPlaylistsRequest.fetchRequestIfNeeded("WL", headers).getPlaylists();
            } catch (Exception ex) {
                Logger.printDebug(() -> "GetPlaylistsRequest failed: " + ex.getMessage());
            }
            final List<Pair<String, String>> choices = new ArrayList<>();
            choices.add(new Pair<>("WL", str("morphe_watch_later")));
            if (playlists != null) {
                for (Pair<String, String> p : playlists) {
                    if (p != null && p.first != null && !"WL".equals(p.first)) {
                        choices.add(p);
                    }
                }
            }
            Utils.runOnMainThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                CustomDialog dlg = new CustomDialog.Builder(activity)
                        .setTitle(str("morphe_multiselect_save_to_playlist"))
                        .setMessage(str("morphe_multiselect_save_desc", String.valueOf(selectedSnapshot.size())))
                        .setCancelButton()
                        .build();

                ScrollView scroll = new ScrollView(activity);
                LinearLayout list = new LinearLayout(activity);
                list.setOrientation(LinearLayout.VERTICAL);
                for (Pair<String, String> target : choices) {
                    TextView row = new TextView(activity);
                    row.setText(target.second == null || target.second.isEmpty() ? target.first : target.second);
                    row.setTextSize(14);
                    row.setTextColor(ThemeUtils.getDialogTitleColor());
                    row.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp10);
                    row.setBackground(CustomDialog.createRoundedBackground(8,
                            Utils.isDarkModeEnabled() ? 0x1AFFFFFF : 0x12000000));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = Dim.dp6;
                    row.setLayoutParams(rlp);
                    row.setOnClickListener(v -> {
                        dlg.dismiss();
                        executeBatchSave(target.first, target.second, selectedSnapshot);
                    });
                    list.addView(row);
                }
                scroll.addView(list);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(38));
                dlg.addContent(scroll, slp);
                dlg.show();
            });
        });
    }

    private static void executeBatchSave(String targetPlaylistId, String targetTitle, List<String> videoIds) {
        Map<String, String> headers = AuthUtils.getRequestHeader();
        Utils.runOnBackgroundThread(() -> {
            int added = 0;
            for (int i = 0; i < videoIds.size(); i += 50) {
                List<String> slice = videoIds.subList(i, Math.min(i + 50, videoIds.size()));
                if (EditPlaylistRequest.batchAdd(targetPlaylistId, slice, headers)) {
                    added += slice.size();
                }
            }
            final int totalAdded = added;
            Utils.runOnMainThread(() -> {
                if (totalAdded > 0) {
                    Utils.showSnackbarShort(str("morphe_multiselect_saved_toast",
                            String.valueOf(totalAdded), targetTitle));
                    exit();
                } else {
                    Utils.showSnackbarShort(str("morphe_playlist_tags_cleanup_failed"));
                }
            });
        });
    }

    private static void confirmBatchDelete(Activity activity) {
        if (SELECTED_IDS.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_multiselect_none_selected"));
            return;
        }
        String pid = activePlaylistId;
        if (pid == null || pid.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_playlist_id"));
            return;
        }
        final List<String> targets;
        synchronized (SELECTED_IDS) {
            targets = new ArrayList<>(SELECTED_IDS);
        }
        new CustomDialog.Builder(activity)
                .setTitle(str("morphe_playlist_tags_cleanup_title"))
                .setMessage(str("morphe_multiselect_delete_confirm", String.valueOf(targets.size())))
                .setOkButton(str("morphe_multiselect_delete_n", String.valueOf(targets.size())),
                        () -> executeBatchDelete(activity, pid, targets))
                .setCancelButton()
                .show();
    }

    private static void executeBatchDelete(Activity activity, String playlistId, List<String> videoIds) {
        if (AuthUtils.isNotLoggedIn()) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_auth"));
            return;
        }
        for (String vid : videoIds) {
            PlaylistOptimisticRemover.markRemovedSilently(playlistId, vid);
        }
        synchronized (HOST_VIDEOS) {
            for (Map.Entry<ComponentHost, String> e : new ArrayList<>(HOST_VIDEOS.entrySet())) {
                ComponentHost host = e.getKey();
                if (host != null && videoIds.contains(e.getValue())) {
                    PlaylistPatch.collapseSwipedRow(host);
                }
            }
        }
        exit();

        Map<String, String> headers = AuthUtils.getRequestHeader();
        Utils.runOnBackgroundThread(() -> {
            int removed = 0;
            try {
                Map<String, String> idToSetId = GetPlaylistItemsRequest.fetchVideoIds(playlistId, headers);
                List<String> setIds = new ArrayList<>();
                List<String> fallbackIds = new ArrayList<>();
                for (String vid : videoIds) {
                    String sid = idToSetId == null ? null : idToSetId.get(vid);
                    if (sid != null && !sid.isEmpty()) {
                        setIds.add(sid);
                    } else {
                        fallbackIds.add(vid);
                    }
                }
                for (int i = 0; i < setIds.size(); i += 50) {
                    List<String> slice = setIds.subList(i, Math.min(i + 50, setIds.size()));
                    if (EditPlaylistRequest.batchRemove(playlistId, slice, null, headers)) {
                        removed += slice.size();
                    }
                }
                for (int i = 0; i < fallbackIds.size(); i += 50) {
                    List<String> slice = fallbackIds.subList(i, Math.min(i + 50, fallbackIds.size()));
                    if (EditPlaylistRequest.batchRemove(playlistId, null, slice, headers)) {
                        removed += slice.size();
                    }
                }
                PlaylistTagsDatabase.getInstance(activity).deleteVideosFromCache(playlistId, videoIds);
            } catch (Exception ex) {
                Logger.printException(() -> "executeBatchDelete failure", ex);
            }
            final int totalRemoved = removed;
            Utils.runOnMainThread(() -> Utils.showSnackbarShort(
                    totalRemoved > 0
                            ? str("morphe_playlist_tags_cleanup_done", String.valueOf(totalRemoved))
                            : str("morphe_playlist_tags_cleanup_failed")));
        });
    }

    private static TextView createBarButton(Context ctx, String text, boolean primary) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setSingleLine(true);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(Dim.dp10, Dim.dp6, Dim.dp10, Dim.dp6);
        tv.setBackground(CustomDialog.createRoundedBackground(14,
                primary ? ThemeUtils.getOkButtonBackgroundColor() : ThemeUtils.getCancelOrNeutralButtonBackgroundColor()));
        tv.setTextColor(primary ? ThemeUtils.getOkButtonTextColor() : ThemeUtils.getCancelOrNeutralButtonTextColor());
        return tv;
    }

    private static LinearLayout.LayoutParams marginRight(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp;
        return lp;
    }
}
