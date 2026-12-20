/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Pair;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.patches.LocalQueuePatch;
import app.morphe.extension.youtube.patches.LoadVideoPatch;
import app.morphe.extension.youtube.patches.PlaylistOptimisticRemover;
import app.morphe.extension.youtube.patches.utils.requests.EditPlaylistRequest;
import app.morphe.extension.youtube.patches.utils.requests.GetPlaylistsRequest;
import app.morphe.extension.youtube.patches.utils.requests.GetPlaylistItemsRequest;
import app.morphe.extension.youtube.patches.AddToQueuePatch;
import app.morphe.extension.youtube.patches.DownloadsPatch;
import app.morphe.extension.youtube.patches.LocalQueuePatch;
import app.morphe.extension.youtube.patches.queue.NativePlaylistQueuePatch;
import app.morphe.extension.youtube.patches.utils.requests.SaveToWatchLaterRequest;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase.ChannelSummary;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase.ChannelTagRule;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase.Snapshot;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsDatabase.TaggedVideo;

/**
 * High-performance SQLite-backed Playlist & Watch Later Tag + Channel Explorer.
 * <p>
 * Uses a recycled {@link ListView} with tag-checked async thumbnails so browsing 5,000+ videos
 * uses ~10 active row views, zero global frame listeners, and &lt;15ms query filtering.
 */
public final class PlaylistTagsExplorerSheet {

    private static final int DIALOG_ANIM_MS = 280;
    private static final int THUMBNAIL_WIDTH = Dim.dp(112);
    private static final int THUMBNAIL_HEIGHT = Dim.dp(63);
    private static final int THUMBNAIL_RADIUS = Dim.dp(8);
    private static final int THUMBNAIL_TIMEOUT_MS = 10_000;

    private static final int[] CHANNEL_AVATAR_PALETTE = {
            0xFFD32F2F, 0xFF7B1FA2, 0xFF303F9F, 0xFF0288D1,
            0xFF00796B, 0xFF388E3C, 0xFFF57C00, 0xFFE64A19,
            0xFF5D4037, 0xFF455A64
    };

    private static WeakReference<PlaylistTagsExplorerSheet> activeSheetRef = new WeakReference<>(null);

    public static void show(@NonNull Activity activity, @NonNull String playlistId) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            PlaylistTagsExplorerSheet existing = activeSheetRef.get();
            if (existing != null && existing.dialog.isShowing()) {
                existing.dialog.dismissImmediately();
            }
            PlaylistTagsExplorerSheet sheet = new PlaylistTagsExplorerSheet(activity, playlistId);
            activeSheetRef = new WeakReference<>(sheet);
            sheet.open();
        } catch (Exception ex) {
            Logger.printException(() -> "PlaylistTagsExplorerSheet show failure", ex);
        }
    }

    private final Activity activity;
    private final String playlistId;
    private final PlaylistTagsDatabase db;
    private final SheetBottomDialog.SlideDialog dialog;

    private final LruCache<String, Bitmap> thumbnailCache = new LruCache<>(120);
    private final Set<String> inFlightThumbnails = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> failedThumbnails = Collections.synchronizedSet(new HashSet<>());

    private final TextView titleView;
    private final TextView subtitleView;
    private final TextView modeToggleBtn;
    private final TextView sortBtn;
    private final TextView durationBtn;
    private final TextView languageBtn;
    private final TextView syncBtn;
    private final LinearLayout chipsContainer;
    private final HorizontalScrollView subChipsScroll;
    private final LinearLayout subChipsContainer;
    private final LinearLayout activeChannelBanner;
    private final TextView activeChannelLabel;
    private final ListView listView;
    private final ProgressBar loadingIndicator;
    private final TextView emptyView;
    private final ExplorerAdapter adapter;
    private final LinearLayout multiSelectBar;
    private final TextView multiSelectCountBtn;
    private final TextView multiSelectDeleteBtn;

    private boolean multiSelectMode = false;
    private final java.util.Set<String> selectedVideoIds = new java.util.LinkedHashSet<>();

    @Nullable
    private Snapshot snapshot;
    private List<TaggedVideo> filteredVideos = Collections.emptyList();
    private List<ChannelSummary> filteredChannels = Collections.emptyList();

    private boolean channelsMode = false;
    private String searchQuery = "";
    private String selectedCategory = PlaylistCategorizer.CATEGORY_ALL;
    @Nullable
    private String expandedGroupName = null;
    @Nullable
    private String selectedChannelKey = null;
    @Nullable
    private String selectedChannelName = null;
    private int durationFilter = PlaylistTagsDatabase.DURATION_ALL;
    private String languageFilter = PlaylistCategorizer.LANG_ALL;
    private int sortMode = PlaylistTagsDatabase.SORT_DEFAULT;

    @Nullable
    private Runnable cancelActiveSync;
    private boolean isSyncing = false;
    private int filterGeneration = 0;
    private final Runnable debouncedFilterTask = this::applyFilterNow;

    private PlaylistTagsExplorerSheet(Activity activity, String playlistId) {
        this.activity = activity;
        this.playlistId = playlistId;
        this.db = PlaylistTagsDatabase.getInstance(activity);

        SheetBottomDialog.DraggableLinearLayout mainLayout = SheetBottomDialog.createMainLayout(activity, null);
        mainLayout.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp12);

        // Top drag handle pill
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(Dim.dp(3));
        handleBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 60));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Dim.dp8;
        mainLayout.addView(handle, handleLp);

        // Header row: Title/Subtitle + Action buttons (Sync, Backup, Close)
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(activity);
        titleView.setText(getDefaultPlaylistLabel(playlistId));
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(ThemeUtils.getDialogTitleColor());
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleView);

        subtitleView = new TextView(activity);
        subtitleView.setText(str("morphe_playlist_tags_loading"));
        subtitleView.setTextSize(12);
        subtitleView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(subtitleView);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        syncBtn = createPillButton(activity, str("morphe_playlist_tags_sync"), false);
        syncBtn.setOnClickListener(v -> startSync(true, false));
        syncBtn.setOnLongClickListener(v -> {
            startSync(true, true);
            return true;
        });
        headerRow.addView(syncBtn, pillMarginRight(Dim.dp(6)));

        TextView backupBtn = createPillButton(activity, str("morphe_playlist_tags_backup"), false);
        backupBtn.setOnClickListener(v -> showBackupDialog());
        headerRow.addView(backupBtn, pillMarginRight(Dim.dp(6)));

        TextView closeBtn = createPillButton(activity, "✕", false);
        closeBtn.setOnClickListener(v -> dismissSheet());
        headerRow.addView(closeBtn);

        mainLayout.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Search input bar (reuses Morphe's styled search bar)
        EditText searchBar = CustomDialog.createSearchBar(
                activity,
                str("morphe_playlist_tags_search_hint"),
                q -> {
                    searchQuery = q == null ? "" : q;
                    mainLayout.removeCallbacks(debouncedFilterTask);
                    mainLayout.postDelayed(debouncedFilterTask, 120);
                }
        );
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.topMargin = Dim.dp8;
        searchLp.bottomMargin = Dim.dp8;
        mainLayout.addView(searchBar, searchLp);

        // Mode & quick filter controls row: [Videos / Channels] [Sort] [Duration]
        HorizontalScrollView controlsScroll = new HorizontalScrollView(activity);
        controlsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout controlsRow = new LinearLayout(activity);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER_VERTICAL);

        modeToggleBtn = createPillButton(activity, str("morphe_playlist_tags_mode_videos"), true);
        modeToggleBtn.setOnClickListener(v -> toggleBrowseMode());
        controlsRow.addView(modeToggleBtn, pillMarginRight(Dim.dp(6)));

        sortBtn = createPillButton(activity, getSortLabel(), false);
        sortBtn.setOnClickListener(v -> cycleSortMode());
        controlsRow.addView(sortBtn, pillMarginRight(Dim.dp(6)));

        durationBtn = createPillButton(activity, getDurationLabel(), false);
        durationBtn.setOnClickListener(v -> cycleDurationFilter());
        controlsRow.addView(durationBtn, pillMarginRight(Dim.dp(6)));

        languageBtn = createPillButton(activity, getLanguageLabel(), false);
        languageBtn.setOnClickListener(v -> cycleLanguageFilter());
        controlsRow.addView(languageBtn, pillMarginRight(Dim.dp(6)));

        TextView rulesBtn = createPillButton(activity, "Tag Rules", false);
        rulesBtn.setOnClickListener(v -> showChannelRulesDialog());
        controlsRow.addView(rulesBtn, pillMarginRight(Dim.dp(6)));

        TextView cleanBtn = createPillButton(activity, str("morphe_playlist_tags_clean"), false);
        cleanBtn.setOnClickListener(v -> showCleanupDialog());
        controlsRow.addView(cleanBtn);

        controlsScroll.addView(controlsRow);
        LinearLayout.LayoutParams controlsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        controlsLp.bottomMargin = Dim.dp6;
        mainLayout.addView(controlsScroll, controlsLp);

        // Category / Parent-Group chip strip (Tier 1)
        HorizontalScrollView chipsScroll = new HorizontalScrollView(activity);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsContainer = new LinearLayout(activity);
        chipsContainer.setOrientation(LinearLayout.HORIZONTAL);
        chipsContainer.setGravity(Gravity.CENTER_VERTICAL);
        chipsScroll.addView(chipsContainer);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsLp.bottomMargin = Dim.dp6;
        mainLayout.addView(chipsScroll, chipsLp);

        // Expandable Sub-Tag chip strip (Tier 2 - shown when a parent group like Trailers or Gaming expands)
        subChipsScroll = new HorizontalScrollView(activity);
        subChipsScroll.setHorizontalScrollBarEnabled(false);
        subChipsScroll.setVisibility(View.GONE);
        subChipsContainer = new LinearLayout(activity);
        subChipsContainer.setOrientation(LinearLayout.HORIZONTAL);
        subChipsContainer.setGravity(Gravity.CENTER_VERTICAL);
        subChipsScroll.addView(subChipsContainer);
        LinearLayout.LayoutParams subChipsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subChipsLp.bottomMargin = Dim.dp8;
        mainLayout.addView(subChipsScroll, subChipsLp);

        // Active Channel Filter Banner (shown when drilled into a specific channel)
        activeChannelBanner = new LinearLayout(activity);
        activeChannelBanner.setOrientation(LinearLayout.HORIZONTAL);
        activeChannelBanner.setGravity(Gravity.CENTER_VERTICAL);
        activeChannelBanner.setPadding(Dim.dp10, Dim.dp6, Dim.dp10, Dim.dp6);
        activeChannelBanner.setBackground(CustomDialog.createRoundedBackground(10,
                withAlpha(ThemeUtils.getOkButtonBackgroundColor(), 36)));
        activeChannelBanner.setVisibility(View.GONE);

        activeChannelLabel = new TextView(activity);
        activeChannelLabel.setTextSize(12);
        activeChannelLabel.setTypeface(Typeface.DEFAULT_BOLD);
        activeChannelLabel.setTextColor(ThemeUtils.getDialogTitleColor());
        activeChannelLabel.setSingleLine(true);
        activeChannelLabel.setEllipsize(TextUtils.TruncateAt.END);
        activeChannelBanner.addView(activeChannelLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tagSelectedChBtn = createPillButton(activity, str("morphe_playlist_tags_set_channel_cat"), false);
        tagSelectedChBtn.setOnClickListener(v -> {
            if (selectedChannelKey != null) {
                showCategoryPickerDialog(
                        selectedChannelName == null ? selectedChannelKey : selectedChannelName,
                        cat -> {
                            Utils.runOnBackgroundThread(() -> {
                                db.setChannelCategory(selectedChannelKey, "", safeStr(selectedChannelName), cat);
                                reloadSnapshotOnMainThread();
                            });
                        }
                );
            }
        });
        activeChannelBanner.addView(tagSelectedChBtn, pillMarginRight(Dim.dp(6)));

        TextView clearChBtn = createPillButton(activity, str("morphe_playlist_tags_clear_filter"), false);
        clearChBtn.setOnClickListener(v -> {
            selectedChannelKey = null;
            selectedChannelName = null;
            updateActiveChannelBanner();
            applyFilterNow();
        });
        activeChannelBanner.addView(clearChBtn);

        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerLp.bottomMargin = Dim.dp8;
        mainLayout.addView(activeChannelBanner, bannerLp);

        // Content Frame: ListView (recycled rows) + Loading indicator + Empty message
        FrameLayout listFrame = new FrameLayout(activity);
        listView = new ListView(activity);
        listView.setDivider(null);
        listView.setDividerHeight(Dim.dp(4));
        listView.setFastScrollEnabled(true);
        adapter = new ExplorerAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> onListItemClick(position));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            onListItemLongClick(position);
            return true;
        });
        listFrame.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadingIndicator = new ProgressBar(activity);
        loadingIndicator.setVisibility(View.GONE);
        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(Dim.dp36, Dim.dp36, Gravity.CENTER);
        listFrame.addView(loadingIndicator, progLp);

        emptyView = new TextView(activity);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setTextSize(14);
        emptyView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
        emptyView.setPadding(Dim.dp20, Dim.dp20, Dim.dp20, Dim.dp20);
        emptyView.setVisibility(View.GONE);
        listFrame.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mainLayout.addView(listFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(50)));

        // Multi-Select Action Bar (shown when user long-presses videos to tick 100+ items)
        multiSelectBar = new LinearLayout(activity);
        multiSelectBar.setOrientation(LinearLayout.HORIZONTAL);
        multiSelectBar.setGravity(Gravity.CENTER_VERTICAL);
        multiSelectBar.setPadding(Dim.dp8, Dim.dp8, Dim.dp8, Dim.dp4);
        multiSelectBar.setVisibility(View.GONE);

        multiSelectCountBtn = createPillButton(activity, str("morphe_multiselect_select_all"), false);
        multiSelectCountBtn.setOnClickListener(v -> selectAllFilteredInMultiSelect());
        multiSelectBar.addView(multiSelectCountBtn, pillMarginRight(Dim.dp6));

        TextView saveSelectedBtn = createPillButton(activity, str("morphe_multiselect_save_to_playlist"), true);
        saveSelectedBtn.setOnClickListener(v -> openSheetSaveTargetPicker());
        multiSelectBar.addView(saveSelectedBtn, pillMarginRight(Dim.dp6));

        TextView queueSelectedBtn = createPillButton(activity, "Queue", false);
        queueSelectedBtn.setOnClickListener(v -> addSelectedToQueue());
        multiSelectBar.addView(queueSelectedBtn, pillMarginRight(Dim.dp6));

        TextView tagSelectedBtn = createPillButton(activity, "Tag", false);
        tagSelectedBtn.setOnClickListener(v -> addCustomTagToSelected());
        multiSelectBar.addView(tagSelectedBtn, pillMarginRight(Dim.dp6));

        multiSelectDeleteBtn = createPillButton(activity, str("morphe_multiselect_delete_selected"), false);
        multiSelectDeleteBtn.setOnClickListener(v -> confirmMultiSelectDelete());
        multiSelectBar.addView(multiSelectDeleteBtn, pillMarginRight(Dim.dp6));

        TextView exitSelectBtn = createPillButton(activity, "✕", false);
        exitSelectBtn.setOnClickListener(v -> exitMultiSelectMode());
        multiSelectBar.addView(exitSelectBtn);

        HorizontalScrollView multiSelectScroll = new HorizontalScrollView(activity);
        multiSelectScroll.setHorizontalScrollBarEnabled(false);
        multiSelectScroll.addView(multiSelectBar);
        mainLayout.addView(multiSelectScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog = SheetBottomDialog.createSlideDialog(activity, mainLayout, DIALOG_ANIM_MS);
        dialog.setOwnerActivity(activity);
        Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityDestroyed(@NonNull Activity a) {
                if (a == activity && dialog.isShowing()) {
                    dialog.dismissImmediately();
                }
            }
            @Override public void onActivityCreated(@NonNull Activity a, @Nullable Bundle b) {}
            @Override public void onActivityStarted(@NonNull Activity a) {}
            @Override public void onActivityResumed(@NonNull Activity a) {}
            @Override public void onActivityPaused(@NonNull Activity a) {}
            @Override public void onActivityStopped(@NonNull Activity a) {}
            @Override public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle b) {}
        };
        dialog.setOnShowListener(d -> activity.getApplication().registerActivityLifecycleCallbacks(lifecycle));
        dialog.setOnDismissListener(d -> {
            activity.getApplication().unregisterActivityLifecycleCallbacks(lifecycle);
            mainLayout.removeCallbacks(debouncedFilterTask);
            if (cancelActiveSync != null) {
                cancelActiveSync.run();
                cancelActiveSync = null;
            }
            thumbnailCache.evictAll();
            inFlightThumbnails.clear();
        });
    }

    private boolean isUiActive() {
        return dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void open() {
        dialog.show();
        loadingIndicator.setVisibility(View.VISIBLE);

        // Step 1: Load existing SQLite cache immediately (<15ms even for 5,000 items).
        Utils.runOnBackgroundThread(() -> {
            Snapshot cached = db.loadSnapshot(playlistId);
            Utils.runOnMainThread(() -> {
                if (!isUiActive()) return;
                if (!cached.allVideos.isEmpty()) {
                    loadingIndicator.setVisibility(View.GONE);
                    onSnapshotLoaded(cached);
                }
                if (PlaylistTagsSyncService.isStale(cached)) {
                    startSync(false);
                } else {
                    updateSyncLabel();
                }
            });
        });
    }

    private void dismissSheet() {
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void startSync(boolean forceMessage) {
        startSync(forceMessage, false);
    }

    private void startSync(boolean forceMessage, boolean forceFullResync) {
        if (cancelActiveSync != null) {
            cancelActiveSync.run();
        }
        isSyncing = true;
        updateSyncLabel();
        if (snapshot == null || snapshot.allVideos.isEmpty()) {
            loadingIndicator.setVisibility(View.VISIBLE);
            emptyView.setVisibility(View.GONE);
        }
        if (forceMessage) {
            Utils.showSnackbarShort(str("morphe_playlist_tags_syncing_toast"));
        }

        cancelActiveSync = PlaylistTagsSyncService.startSync(activity, playlistId, forceFullResync,
                new PlaylistTagsSyncService.SyncListener() {
                    @Override
                    public void onSnapshotUpdated(Snapshot updated, int pagesFetched, boolean isComplete) {
                        if (!isUiActive()) return;
                        isSyncing = !isComplete;
                        loadingIndicator.setVisibility(View.GONE);
                        onSnapshotLoaded(updated, true);
                        if (isComplete && forceMessage) {
                            Utils.showSnackbarShort(str("morphe_playlist_tags_synced_toast",
                                    String.valueOf(updated.allVideos.size())));
                        }
                    }

                    @Override
                    public void onSyncError(@Nullable Exception ex) {
                        if (!isUiActive()) return;
                        isSyncing = false;
                        loadingIndicator.setVisibility(View.GONE);
                        updateSyncLabel();
                        if (snapshot == null || snapshot.allVideos.isEmpty()) {
                            emptyView.setText(str("morphe_playlist_tags_sync_failed"));
                            emptyView.setVisibility(View.VISIBLE);
                        } else {
                            Utils.showSnackbarShort(str("morphe_playlist_tags_sync_failed"));
                        }
                    }
                });
    }

    private void reloadSnapshotOnMainThread() {
        Snapshot refreshed = db.loadSnapshot(playlistId);
        Utils.runOnMainThread(() -> {
            if (isUiActive()) {
                onSnapshotLoaded(refreshed, true);
            }
        });
    }

    private void onSnapshotLoaded(Snapshot snap) {
        onSnapshotLoaded(snap, true);
    }

    private void onSnapshotLoaded(Snapshot snap, boolean isIncrementalSync) {
        this.snapshot = snap;
        String resolvedTitle = snap.meta.title.isEmpty() ? getDefaultPlaylistLabel(playlistId) : snap.meta.title;
        titleView.setText(resolvedTitle);
        rebuildCategoryChips();
        updateActiveChannelBanner();
        updateSyncLabel();
        applyFilterNow(!isIncrementalSync);
    }

    private void updateSyncLabel() {
        Snapshot snap = this.snapshot;
        if (snap == null || snap.allVideos.isEmpty()) {
            subtitleView.setText(isSyncing
                    ? str("morphe_playlist_tags_syncing")
                    : str("morphe_playlist_tags_empty"));
            syncBtn.setText(isSyncing
                    ? str("morphe_playlist_tags_syncing")
                    : str("morphe_playlist_tags_sync"));
            return;
        }
        String countText = str("morphe_playlist_tags_header_stats",
                String.valueOf(snap.allVideos.size()),
                String.valueOf(snap.channels.size()));
        if (isSyncing) {
            subtitleView.setText(countText + " • " + str("morphe_playlist_tags_syncing"));
            syncBtn.setText(str("morphe_playlist_tags_syncing"));
        } else {
            subtitleView.setText(countText + " • " + formatAge(snap.meta.lastSyncedMs));
            syncBtn.setText(str("morphe_playlist_tags_sync"));
        }
    }

    private void rebuildCategoryChips() {
        HorizontalScrollView chipsScroll = chipsContainer.getParent() instanceof HorizontalScrollView hs ? hs : null;
        final int prevScrollX = chipsScroll != null ? chipsScroll.getScrollX() : 0;
        chipsContainer.removeAllViews();
        subChipsContainer.removeAllViews();
        Snapshot snap = this.snapshot;
        if (snap == null || snap.allVideos.isEmpty()) {
            subChipsScroll.setVisibility(View.GONE);
            return;
        }

        // 1. Pinned "All (N)" chip
        boolean allSelected = PlaylistCategorizer.CATEGORY_ALL.equals(selectedCategory);
        TextView allChip = createPillButton(activity,
                str("morphe_playlist_tags_all") + " (" + snap.allVideos.size() + ")", allSelected);
        allChip.setOnClickListener(v -> {
            selectedCategory = PlaylistCategorizer.CATEGORY_ALL;
            expandedGroupName = null;
            rebuildCategoryChips();
            applyFilterNow();
        });
        chipsContainer.addView(allChip, pillMarginRight(Dim.dp(6)));

        // 2. Parent Group chips with expandable sub-tags (Trailers, Gaming, Tech, Entertainment, etc.)
        for (PlaylistCategorizer.ParentGroup group : PlaylistCategorizer.PARENT_GROUPS) {
            int groupCount = snap.countForFilter(group.filterKey());
            if (groupCount <= 0) continue;

            boolean isExpanded = group.name.equals(expandedGroupName);
            boolean isGroupOrChildSelected = group.filterKey().equals(selectedCategory)
                    || group.subCategories.contains(selectedCategory);
            boolean hasMultipleChildren = group.subCategories.size() > 1;
            String chevron = hasMultipleChildren ? (isExpanded ? " ▴" : " ▾") : "";
            TextView groupChip = createPillButton(activity,
                    group.name + " (" + groupCount + ")" + chevron,
                    isGroupOrChildSelected || isExpanded);

            groupChip.setOnClickListener(v -> {
                if (!hasMultipleChildren) {
                    expandedGroupName = null;
                    selectedCategory = group.subCategories.get(0);
                } else if (isExpanded && group.filterKey().equals(selectedCategory)) {
                    // Tapping already-open group pill again collapses & shows All.
                    expandedGroupName = null;
                    selectedCategory = PlaylistCategorizer.CATEGORY_ALL;
                } else {
                    expandedGroupName = group.name;
                    selectedCategory = group.filterKey();
                }
                rebuildCategoryChips();
                applyFilterNow();
            });
            chipsContainer.addView(groupChip, pillMarginRight(Dim.dp(6)));
        }

        // 3. Custom User Tags group (if any custom tags exist)
        if (!snap.customTagNames.isEmpty()) {
            String customKey = PlaylistCategorizer.GROUP_PREFIX + PlaylistCategorizer.GROUP_CUSTOM;
            int customCount = snap.countForFilter(customKey);
            if (customCount > 0) {
                boolean isExpanded = PlaylistCategorizer.GROUP_CUSTOM.equals(expandedGroupName);
                boolean isCustomSelected = customKey.equals(selectedCategory)
                        || snap.customTagSet.contains(selectedCategory);
                TextView customChip = createPillButton(activity,
                        str("morphe_playlist_tags_custom_group") + " (" + customCount + ")" + (isExpanded ? " ▴" : " ▾"),
                        isCustomSelected || isExpanded);
                customChip.setOnClickListener(v -> {
                    if (isExpanded && customKey.equals(selectedCategory)) {
                        expandedGroupName = null;
                        selectedCategory = PlaylistCategorizer.CATEGORY_ALL;
                    } else {
                        expandedGroupName = PlaylistCategorizer.GROUP_CUSTOM;
                        selectedCategory = customKey;
                    }
                    rebuildCategoryChips();
                    applyFilterNow();
                });
                chipsContainer.addView(customChip, pillMarginRight(Dim.dp(6)));
            }
        }

        // 4. Other (uncategorized remainder)
        int otherCount = snap.countForFilter(PlaylistCategorizer.CATEGORY_OTHER);
        if (otherCount > 0) {
            boolean otherSelected = PlaylistCategorizer.CATEGORY_OTHER.equals(selectedCategory);
            TextView otherChip = createPillButton(activity,
                    PlaylistCategorizer.CATEGORY_OTHER + " (" + otherCount + ")", otherSelected);
            otherChip.setOnClickListener(v -> {
                expandedGroupName = null;
                selectedCategory = PlaylistCategorizer.CATEGORY_OTHER;
                rebuildCategoryChips();
                applyFilterNow();
            });
            chipsContainer.addView(otherChip, pillMarginRight(Dim.dp(6)));
        }

        // Populate Tier-2 sub-tags if a multi-child parent group is expanded
        buildExpandedSubChips(snap);
        if (chipsScroll != null && prevScrollX > 0) {
            chipsScroll.post(() -> chipsScroll.scrollTo(prevScrollX, 0));
        }
    }

    private void buildExpandedSubChips(Snapshot snap) {
        if (expandedGroupName == null) {
            subChipsScroll.setVisibility(View.GONE);
            return;
        }
        if (PlaylistCategorizer.GROUP_CUSTOM.equals(expandedGroupName)) {
            String customKey = PlaylistCategorizer.GROUP_PREFIX + PlaylistCategorizer.GROUP_CUSTOM;
            int total = snap.countForFilter(customKey);
            TextView allCustom = createSubPill(str("morphe_playlist_tags_group_all",
                    str("morphe_playlist_tags_custom_group")) + " (" + total + ")", customKey.equals(selectedCategory));
            allCustom.setOnClickListener(v -> {
                selectedCategory = customKey;
                rebuildCategoryChips();
                applyFilterNow();
            });
            subChipsContainer.addView(allCustom, pillMarginRight(Dim.dp(6)));

            for (String tag : snap.customTagNames) {
                int c = snap.countForFilter(tag);
                if (c <= 0) continue;
                TextView sub = createSubPill("#" + tag + " (" + c + ")", tag.equals(selectedCategory));
                sub.setOnClickListener(v -> {
                    selectedCategory = tag;
                    rebuildCategoryChips();
                    applyFilterNow();
                });
                subChipsContainer.addView(sub, pillMarginRight(Dim.dp(6)));
            }
            subChipsScroll.setVisibility(View.VISIBLE);
            return;
        }

        PlaylistCategorizer.ParentGroup activeGroup = null;
        for (PlaylistCategorizer.ParentGroup g : PlaylistCategorizer.PARENT_GROUPS) {
            if (g.name.equals(expandedGroupName)) {
                activeGroup = g;
                break;
            }
        }
        if (activeGroup == null || activeGroup.subCategories.size() <= 1) {
            subChipsScroll.setVisibility(View.GONE);
            return;
        }

        String groupKey = activeGroup.filterKey();
        int groupTotal = snap.countForFilter(groupKey);
        TextView allInGroup = createSubPill(
                str("morphe_playlist_tags_group_all", activeGroup.name) + " (" + groupTotal + ")",
                groupKey.equals(selectedCategory));
        allInGroup.setOnClickListener(v -> {
            selectedCategory = groupKey;
            rebuildCategoryChips();
            applyFilterNow();
        });
        subChipsContainer.addView(allInGroup, pillMarginRight(Dim.dp(6)));

        int shownChildren = 0;
        for (String subCat : activeGroup.subCategories) {
            int c = snap.countForFilter(subCat);
            if (c <= 0) continue;
            shownChildren++;
            TextView subChip = createSubPill(subCat + " (" + c + ")", subCat.equals(selectedCategory));
            subChip.setOnClickListener(v -> {
                selectedCategory = subCat;
                rebuildCategoryChips();
                applyFilterNow();
            });
            subChipsContainer.addView(subChip, pillMarginRight(Dim.dp(6)));
        }
        subChipsScroll.setVisibility(shownChildren > 0 ? View.VISIBLE : View.GONE);
    }

    private TextView createSubPill(String text, boolean selected) {
        TextView btn = new TextView(activity);
        btn.setText(text);
        btn.setTextSize(11.5f);
        btn.setSingleLine(true);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(Dim.dp(9), Dim.dp(4), Dim.dp(9), Dim.dp(4));
        updatePillAppearance(btn, selected);
        return btn;
    }

    private void toggleBrowseMode() {
        channelsMode = !channelsMode;
        modeToggleBtn.setText(channelsMode
                ? str("morphe_playlist_tags_mode_channels")
                : str("morphe_playlist_tags_mode_videos"));
        updatePillAppearance(modeToggleBtn, true);
        durationBtn.setVisibility(channelsMode ? View.GONE : View.VISIBLE);
        languageBtn.setVisibility(channelsMode ? View.GONE : View.VISIBLE);
        sortBtn.setVisibility(channelsMode ? View.GONE : View.VISIBLE);
        applyFilterNow();
    }

    private void cycleSortMode() {
        sortMode = (sortMode + 1) % 5;
        sortBtn.setText(getSortLabel());
        updatePillAppearance(sortBtn, sortMode != PlaylistTagsDatabase.SORT_DEFAULT);
        applyFilterNow();
    }

    private void cycleDurationFilter() {
        durationFilter = (durationFilter + 1) % 3;
        durationBtn.setText(getDurationLabel());
        updatePillAppearance(durationBtn, durationFilter != PlaylistTagsDatabase.DURATION_ALL);
        applyFilterNow();
    }

    private void cycleLanguageFilter() {
        languageFilter = switch (languageFilter) {
            case PlaylistCategorizer.LANG_ALL -> PlaylistCategorizer.LANG_ENGLISH;
            case PlaylistCategorizer.LANG_ENGLISH -> PlaylistCategorizer.LANG_HINDI;
            case PlaylistCategorizer.LANG_HINDI -> PlaylistCategorizer.LANG_OTHER;
            default -> PlaylistCategorizer.LANG_ALL;
        };
        languageBtn.setText(getLanguageLabel());
        updatePillAppearance(languageBtn, !PlaylistCategorizer.LANG_ALL.equals(languageFilter));
        applyFilterNow();
    }

    private void updateActiveChannelBanner() {
        if (selectedChannelKey == null || selectedChannelKey.isEmpty() || channelsMode) {
            activeChannelBanner.setVisibility(View.GONE);
            return;
        }
        String name = selectedChannelName == null || selectedChannelName.isEmpty()
                ? selectedChannelKey : selectedChannelName;
        activeChannelLabel.setText(str("morphe_playlist_tags_channel_banner", name));
        activeChannelBanner.setVisibility(View.VISIBLE);
    }

    private void applyFilterNow() {
        applyFilterNow(true);
    }

    private void applyFilterNow(boolean resetScroll) {
        final Snapshot snap = this.snapshot;
        if (snap == null) return;

        final int gen = ++filterGeneration;
        final String q = searchQuery;
        final String cat = selectedCategory;
        final String chKey = selectedChannelKey;
        final int dur = durationFilter;
        final String lang = languageFilter;
        final int sort = sortMode;
        final boolean chMode = channelsMode;

        Utils.runOnBackgroundThread(() -> {
            if (chMode) {
                List<ChannelSummary> channels = snap.filterChannels(q, cat);
                Utils.runOnMainThread(() -> {
                    if (gen != filterGeneration || !dialog.isShowing()) return;
                    int firstPos = listView.getFirstVisiblePosition();
                    View firstChild = listView.getChildAt(0);
                    int topOffset = firstChild == null ? 0 : firstChild.getTop();
                    filteredChannels = channels;
                    adapter.notifyDataSetChanged();
                    if (resetScroll) {
                        listView.setSelection(0);
                    } else if (!channels.isEmpty()) {
                        listView.setSelectionFromTop(Math.min(firstPos, channels.size() - 1), topOffset);
                    }
                    emptyView.setVisibility(channels.isEmpty() ? View.VISIBLE : View.GONE);
                    emptyView.setText(str("morphe_playlist_tags_no_matches"));
                });
            } else {
                List<TaggedVideo> videos = snap.filterVideos(q, cat, chKey, dur, lang, sort);
                Utils.runOnMainThread(() -> {
                    if (gen != filterGeneration || !dialog.isShowing()) return;
                    int firstPos = listView.getFirstVisiblePosition();
                    View firstChild = listView.getChildAt(0);
                    int topOffset = firstChild == null ? 0 : firstChild.getTop();
                    filteredVideos = videos;
                    adapter.notifyDataSetChanged();
                    if (resetScroll) {
                        listView.setSelection(0);
                    } else if (!videos.isEmpty()) {
                        listView.setSelectionFromTop(Math.min(firstPos, videos.size() - 1), topOffset);
                    }
                    emptyView.setVisibility(videos.isEmpty() ? View.VISIBLE : View.GONE);
                    emptyView.setText(str("morphe_playlist_tags_no_matches"));
                });
            }
        });
    }

    private boolean isScopedFilterActive() {
        return !PlaylistCategorizer.CATEGORY_ALL.equals(selectedCategory)
                || (selectedChannelKey != null && !selectedChannelKey.isEmpty())
                || (searchQuery != null && !searchQuery.trim().isEmpty())
                || durationFilter != PlaylistTagsDatabase.DURATION_ALL
                || !PlaylistCategorizer.LANG_ALL.equals(languageFilter)
                || sortMode != PlaylistTagsDatabase.SORT_DEFAULT;
    }

    private String buildActiveScopeLabel() {
        if (selectedChannelName != null && !selectedChannelName.isEmpty()) {
            return selectedChannelName;
        }
        if (selectedCategory != null && selectedCategory.startsWith(PlaylistCategorizer.GROUP_PREFIX)) {
            return selectedCategory.substring(PlaylistCategorizer.GROUP_PREFIX.length());
        }
        if (selectedCategory != null && !PlaylistCategorizer.CATEGORY_ALL.equals(selectedCategory)) {
            return selectedCategory;
        }
        return getDefaultPlaylistLabel(playlistId);
    }

    private void onListItemClick(int position) {
        if (channelsMode) {
            if (position < 0 || position >= filteredChannels.size()) return;
            ChannelSummary ch = filteredChannels.get(position);
            selectedChannelKey = ch.channelKey;
            selectedChannelName = ch.channelName;
            channelsMode = false;
            modeToggleBtn.setText(str("morphe_playlist_tags_mode_videos"));
            durationBtn.setVisibility(View.VISIBLE);
            languageBtn.setVisibility(View.VISIBLE);
            sortBtn.setVisibility(View.VISIBLE);
            updateActiveChannelBanner();
            applyFilterNow(true);
            return;
        }

        if (position < 0 || position >= filteredVideos.size()) return;
        TaggedVideo video = filteredVideos.get(position);
        if (multiSelectMode) {
            toggleSelectedVideo(video.videoId);
            return;
        }
        boolean scoped = isScopedFilterActive();
        String url;
        if (scoped) {
            int remainingEnd = Math.min(filteredVideos.size(), position + 1 + 199);
            java.util.List<LocalQueuePatch.Item> upcoming = new java.util.ArrayList<>(
                    Math.max(0, remainingEnd - (position + 1)));
            for (int i = position + 1; i < remainingEnd; i++) {
                TaggedVideo next = filteredVideos.get(i);
                upcoming.add(new LocalQueuePatch.Item(next.videoId, next.title, next.channelName));
            }
            String scopeLabel = buildActiveScopeLabel();
            LocalQueuePatch.enqueueFilteredTagPlayback(scopeLabel, upcoming);
            if (!upcoming.isEmpty()) {
                Utils.showSnackbarShort(str("morphe_playlist_tags_queue_toast",
                        String.valueOf(upcoming.size()), scopeLabel));
            }
            url = "https://www.youtube.com/watch?v=" + video.videoId;
        } else {
            url = "https://www.youtube.com/watch?v=" + video.videoId + "&list=" + playlistId;
        }
        dismissSheet();
        Utils.runOnMainThreadDelayed(() -> LoadVideoPatch.openUrl(url, false), DIALOG_ANIM_MS);
    }

    private void onListItemLongClick(int position) {
        if (channelsMode) {
            if (position < 0 || position >= filteredChannels.size()) return;
            ChannelSummary ch = filteredChannels.get(position);
            showChannelActionDialog(ch);
            return;
        }
        if (position < 0 || position >= filteredVideos.size()) return;
        TaggedVideo video = filteredVideos.get(position);
        if (!multiSelectMode) {
            multiSelectMode = true;
            selectedVideoIds.clear();
            selectedVideoIds.add(video.videoId);
            updateMultiSelectBar();
            adapter.notifyDataSetChanged();
        } else {
            showVideoActionDialog(video);
        }
    }

    private void toggleSelectedVideo(String videoId) {
        if (!selectedVideoIds.add(videoId)) {
            selectedVideoIds.remove(videoId);
        }
        updateMultiSelectBar();
        adapter.notifyDataSetChanged();
    }

    private void exitMultiSelectMode() {
        multiSelectMode = false;
        selectedVideoIds.clear();
        multiSelectBar.setVisibility(View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void selectAllFilteredInMultiSelect() {
        boolean allSelected = !filteredVideos.isEmpty();
        for (TaggedVideo v : filteredVideos) {
            if (!selectedVideoIds.contains(v.videoId)) {
                allSelected = false;
                break;
            }
        }
        if (allSelected) {
            for (TaggedVideo v : filteredVideos) {
                selectedVideoIds.remove(v.videoId);
            }
        } else {
            for (TaggedVideo v : filteredVideos) {
                selectedVideoIds.add(v.videoId);
            }
        }
        updateMultiSelectBar();
        adapter.notifyDataSetChanged();
    }

    private void updateMultiSelectBar() {
        multiSelectBar.setVisibility(multiSelectMode ? View.VISIBLE : View.GONE);
        int count = selectedVideoIds.size();
        multiSelectCountBtn.setText(str("morphe_multiselect_select_all") + " (" + count + ")");
        multiSelectDeleteBtn.setText(count > 0
                ? str("morphe_multiselect_delete_n", String.valueOf(count))
                : str("morphe_multiselect_delete_selected"));
    }

    private List<TaggedVideo> resolveSelectedTaggedVideos() {
        Snapshot snap = this.snapshot;
        if (snap == null || selectedVideoIds.isEmpty()) return Collections.emptyList();
        List<TaggedVideo> result = new ArrayList<>();
        for (TaggedVideo v : snap.allVideos) {
            if (selectedVideoIds.contains(v.videoId)) {
                result.add(v);
            }
        }
        return result;
    }

    private void confirmMultiSelectDelete() {
        List<TaggedVideo> targets = resolveSelectedTaggedVideos();
        if (targets.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_multiselect_none_selected"));
            return;
        }
        confirmBatchRemove(targets);
    }

    private void openSheetSaveTargetPicker() {
        List<TaggedVideo> targets = resolveSelectedTaggedVideos();
        if (targets.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_multiselect_none_selected"));
            return;
        }
        if (AuthUtils.isNotLoggedIn()) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_auth"));
            return;
        }
        List<String> videoIds = new ArrayList<>(targets.size());
        for (TaggedVideo t : targets) {
            if (!t.isUnavailable && !t.videoId.startsWith("__unavail_")) {
                videoIds.add(t.videoId);
            }
        }
        if (videoIds.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_playlist_tags_none_unavailable"));
            return;
        }
        java.util.Map<String, String> headers = AuthUtils.getRequestHeader();
        Utils.runOnBackgroundThread(() -> {
            List<Pair<String, String>> playlists = null;
            try {
                playlists = GetPlaylistsRequest.fetchRequestIfNeeded("WL", headers).getPlaylists();
            } catch (Exception ex) {
                Logger.printDebug(() -> "GetPlaylistsRequest failed: " + ex.getMessage());
            }
            List<Pair<String, String>> choices = new ArrayList<>();
            choices.add(new Pair<>("WL", str("morphe_watch_later")));
            if (playlists != null) {
                for (Pair<String, String> p : playlists) {
                    if (p != null && p.first != null && !"WL".equals(p.first)) {
                        choices.add(p);
                    }
                }
            }
            Utils.runOnMainThread(() -> {
                if (!isUiActive()) return;
                CustomDialog dlg = new CustomDialog.Builder(activity)
                        .setTitle(str("morphe_multiselect_save_to_playlist"))
                        .setMessage(str("morphe_multiselect_save_desc", String.valueOf(videoIds.size())))
                        .setCancelButton()
                        .build();
                ScrollView scroll = new ScrollView(activity);
                LinearLayout list = new LinearLayout(activity);
                list.setOrientation(LinearLayout.VERTICAL);
                for (Pair<String, String> target : choices) {
                    String label = (target.second == null || target.second.isEmpty()) ? target.first : target.second;
                    list.addView(createDialogOptionRow(label, () -> {
                        dlg.dismiss();
                        executeBatchSaveFromSheet(target.first, label, videoIds);
                    }));
                }
                scroll.addView(list);
                dlg.addContent(scroll, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(36)));
                dlg.show();
            });
        });
    }

    private void executeBatchSaveFromSheet(String targetPlaylistId, String targetTitle, List<String> videoIds) {
        java.util.Map<String, String> headers = AuthUtils.getRequestHeader();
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
                    exitMultiSelectMode();
                } else {
                    Utils.showSnackbarShort(str("morphe_playlist_tags_cleanup_failed"));
                }
            });
        });
    }

    private void showChannelActionDialog(ChannelSummary ch) {
        showCategoryPickerDialog(
                str("morphe_playlist_tags_assign_channel_title", ch.channelName),
                chosen -> Utils.runOnBackgroundThread(() -> {
                    db.setChannelCategory(ch.channelKey, ch.channelId, ch.channelName, chosen);
                    reloadSnapshotOnMainThread();
                })
        );
    }

    private void showVideoActionDialog(TaggedVideo video) {
        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle(video.title)
                .setMessage(video.channelName + " • " + video.effectiveCategory)
                .setCancelButton()
                .build();

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(0, Dim.dp4, 0, Dim.dp8);

        if (!video.channelKey.isEmpty()) {
            actions.addView(createDialogOptionRow(str("morphe_playlist_tags_filter_channel", video.channelName), () -> {
                dlg.dismiss();
                selectedChannelKey = video.channelKey;
                selectedChannelName = video.channelName;
                channelsMode = false;
                updateActiveChannelBanner();
                applyFilterNow();
            }));
            actions.addView(createDialogOptionRow(str("morphe_playlist_tags_set_channel_for", video.channelName), () -> {
                dlg.dismiss();
                showCategoryPickerDialog(
                        str("morphe_playlist_tags_assign_channel_title", video.channelName),
                        chosen -> Utils.runOnBackgroundThread(() -> {
                            db.setChannelCategory(video.channelKey, video.channelId, video.channelName, chosen);
                            reloadSnapshotOnMainThread();
                        })
                );
            }));
        }

        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_set_video_cat"), () -> {
            dlg.dismiss();
            showCategoryPickerDialog(
                    str("morphe_playlist_tags_set_video_cat"),
                    chosen -> Utils.runOnBackgroundThread(() -> {
                        db.setVideoCategoryOverride(video.videoId, chosen);
                        reloadSnapshotOnMainThread();
                    })
            );
        }));

        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_edit_custom_tags"), () -> {
            dlg.dismiss();
            showCustomTagsEditor(video);
        }));

        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_copy_link"), () -> {
            dlg.dismiss();
            Utils.setClipboard("https://youtu.be/" + video.videoId);
            Utils.showSnackbarShort(str("morphe_share_copy_link_button_success"));
        }));

        dlg.addContent(actions);
        dlg.show();
    }

    private void showCategoryPickerDialog(String title, java.util.function.Consumer<String> onSelected) {
        Utils.runOnBackgroundThread(() -> {
            List<String> knownTags = db.getAllKnownTagNames();
            Utils.runOnMainThread(() -> {
                EditText customInput = CustomDialog.createEditText(activity);
                customInput.setHint(str("morphe_playlist_tags_custom_hint"));

                CustomDialog dlg = new CustomDialog.Builder(activity)
                        .setTitle(title)
                        .setMessage(str("morphe_playlist_tags_pick_or_type"))
                        .setEditText(customInput)
                        .setOkButton(str("morphe_playlist_tags_apply"), () -> {
                            String typed = customInput.getText() == null ? "" : customInput.getText().toString().trim();
                            if (!typed.isEmpty()) {
                                onSelected.accept(typed);
                            }
                        })
                        .setCancelButton()
                        .setNeutralButton(str("morphe_playlist_tags_reset_auto"), () -> onSelected.accept(""))
                        .build();

                ScrollView scroll = new ScrollView(activity);
                LinearLayout list = new LinearLayout(activity);
                list.setOrientation(LinearLayout.VERTICAL);

                for (String cat : knownTags) {
                    list.addView(createDialogOptionRow(cat, () -> {
                        dlg.dismiss();
                        onSelected.accept(cat);
                    }));
                }
                scroll.addView(list);

                LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(34));
                scrollLp.bottomMargin = Dim.dp8;
                dlg.addContent(scroll, scrollLp);
                dlg.show();
            });
        });
    }

    private void showCustomTagsEditor(TaggedVideo video) {
        EditText input = CustomDialog.createEditText(activity);
        input.setHint(str("morphe_playlist_tags_custom_tags_hint"));
        input.setText(PlaylistTagsDatabase.joinUniqueTags(video.customTags));

        new CustomDialog.Builder(activity)
                .setTitle(str("morphe_playlist_tags_edit_custom_tags"))
                .setMessage(str("morphe_playlist_tags_comma_separated"))
                .setEditText(input)
                .setOkButton(str("morphe_playlist_tags_apply"), () -> {
                    String raw = input.getText() == null ? "" : input.getText().toString();
                    List<String> tags = PlaylistTagsDatabase.parseCustomTags(raw);
                    Utils.runOnBackgroundThread(() -> {
                        db.setVideoCustomTags(video.videoId, tags);
                        reloadSnapshotOnMainThread();
                    });
                })
                .setCancelButton()
                .show();
    }

    private void showBackupDialog() {
        EditText pasteBox = CustomDialog.createEditText(activity);
        pasteBox.setHint(str("morphe_playlist_tags_restore_hint"));
        pasteBox.setMaxLines(4);

        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                    String text = clip.getItemAt(0).getText().toString().trim();
                    if (text.startsWith("{") && text.contains("\"channels\"")) {
                        pasteBox.setText(text);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        new CustomDialog.Builder(activity)
                .setTitle(str("morphe_playlist_tags_backup_title"))
                .setMessage(str("morphe_playlist_tags_backup_desc"))
                .setEditText(pasteBox)
                .setOkButton(str("morphe_playlist_tags_restore"), () -> {
                    String json = pasteBox.getText() == null ? "" : pasteBox.getText().toString().trim();
                    if (json.isEmpty()) return;
                    Utils.runOnBackgroundThread(() -> {
                        try {
                            int count = db.importOverridesJson(json);
                            Utils.runOnMainThread(() -> {
                                Utils.showSnackbarShort(str("morphe_playlist_tags_restored_toast",
                                        String.valueOf(count)));
                                reloadSnapshotOnMainThread();
                            });
                        } catch (Exception ex) {
                            Utils.runOnMainThread(() ->
                                    Utils.showSnackbarShort(str("morphe_playlist_tags_invalid_backup")));
                        }
                    });
                })
                .setCancelButton()
                .setNeutralButton(str("morphe_playlist_tags_export"), () -> Utils.runOnBackgroundThread(() -> {
                    try {
                        String json = db.exportOverridesJson();
                        Utils.runOnMainThread(() -> {
                            Utils.setClipboard(json);
                            Utils.showSnackbarShort(str("morphe_playlist_tags_exported_toast"));
                        });
                    } catch (Exception ex) {
                        Logger.printException(() -> "exportOverridesJson failure", ex);
                    }
                }))
                .show();
    }

    private TextView createDialogOptionRow(String label, Runnable onClick) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextSize(14);
        tv.setTextColor(ThemeUtils.getDialogTextColor());
        tv.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp10);
        tv.setBackground(CustomDialog.createRoundedBackground(8,
                withAlpha(ThemeUtils.getDialogTextColor(), 16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Dim.dp6;
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static TextView createPillButton(Context context, String text, boolean selected) {
        TextView btn = new TextView(context);
        btn.setText(text);
        btn.setTextSize(12);
        btn.setSingleLine(true);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(Dim.dp10, Dim.dp6, Dim.dp10, Dim.dp6);
        updatePillAppearance(btn, selected);
        return btn;
    }

    private static void updatePillAppearance(TextView btn, boolean selected) {
        int bg = selected
                ? ThemeUtils.getOkButtonBackgroundColor()
                : ThemeUtils.getCancelOrNeutralButtonBackgroundColor();
        int fg = selected
                ? ThemeUtils.getOkButtonTextColor()
                : ThemeUtils.getCancelOrNeutralButtonTextColor();
        btn.setBackground(CustomDialog.createRoundedBackground(16, bg));
        btn.setTextColor(fg);
    }

    private static LinearLayout.LayoutParams pillMarginRight(int dpRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dpRight;
        return lp;
    }

    private String getSortLabel() {
        return switch (sortMode) {
            case PlaylistTagsDatabase.SORT_LONGEST -> str("morphe_playlist_tags_sort_longest");
            case PlaylistTagsDatabase.SORT_SHORTEST -> str("morphe_playlist_tags_sort_shortest");
            case PlaylistTagsDatabase.SORT_TITLE_AZ -> str("morphe_playlist_tags_sort_az");
            case PlaylistTagsDatabase.SORT_OLDEST -> "Oldest";
            default -> str("morphe_playlist_tags_sort_default");
        };
    }

    private String getDurationLabel() {
        return switch (durationFilter) {
            case PlaylistTagsDatabase.DURATION_SHORT_UNDER_5M -> "< 5m";
            case PlaylistTagsDatabase.DURATION_LONG_OVER_20M -> "20m+";
            default -> str("morphe_playlist_tags_len_all");
        };
    }

    private String getLanguageLabel() {
        return switch (languageFilter) {
            case PlaylistCategorizer.LANG_ENGLISH -> "English";
            case PlaylistCategorizer.LANG_HINDI -> "Hindi";
            case PlaylistCategorizer.LANG_OTHER -> "Other Lang";
            default -> "All Lang";
        };
    }

    private static String getDefaultPlaylistLabel(String playlistId) {
        if ("WL".equals(playlistId)) return "Watch Later";
        if ("LL".equals(playlistId)) return "Liked Videos";
        return "Playlist";
    }

    private static String formatAge(long lastSyncedMs) {
        if (lastSyncedMs <= 0) return "";
        long diffMin = Math.max(0L, TimeUnit.MILLISECONDS.toMinutes(System.currentTimeMillis() - lastSyncedMs));
        if (diffMin < 1) return "just now";
        if (diffMin < 60) return diffMin + "m ago";
        long diffHours = diffMin / 60;
        if (diffHours < 24) return diffHours + "h ago";
        return (diffHours / 24) + "d ago";
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static String safeStr(@Nullable String s) {
        return s == null ? "" : s;
    }

    private void bindThumbnail(ImageView imageView, String url) {
        imageView.setTag(url);
        if (url == null || url.isEmpty()) {
            imageView.setImageDrawable(null);
            return;
        }
        Bitmap cached = thumbnailCache.get(url);
        if (cached != null && !cached.isRecycled()) {
            imageView.setImageBitmap(cached);
            return;
        }
        imageView.setImageDrawable(null);
        if (failedThumbnails.contains(url) || !inFlightThumbnails.add(url)) {
            return;
        }

        Utils.runOnBackgroundThread(() -> {
            Bitmap downloaded = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(THUMBNAIL_TIMEOUT_MS);
                conn.setReadTimeout(THUMBNAIL_TIMEOUT_MS);
                conn.setInstanceFollowRedirects(true);
                if (conn.getResponseCode() == 200) {
                    try (InputStream is = conn.getInputStream()) {
                        downloaded = BitmapFactory.decodeStream(is);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
                inFlightThumbnails.remove(url);
            }

            if (downloaded != null) {
                thumbnailCache.put(url, downloaded);
                final Bitmap ready = downloaded;
                Utils.runOnMainThread(() -> {
                    if (dialog.isShowing() && url.equals(imageView.getTag())) {
                        imageView.setImageBitmap(ready);
                    }
                });
            } else {
                failedThumbnails.add(url);
            }
        });
    }

    private final class ExplorerAdapter extends BaseAdapter {

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return channelsMode ? 1 : 0;
        }

        @Override
        public int getCount() {
            return channelsMode ? filteredChannels.size() : filteredVideos.size();
        }

        @Override
        public Object getItem(int position) {
            return channelsMode ? filteredChannels.get(position) : filteredVideos.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (channelsMode) {
                ChannelHolder holder;
                if (convertView == null || !(convertView.getTag() instanceof ChannelHolder)) {
                    convertView = createChannelRow();
                    holder = (ChannelHolder) convertView.getTag();
                } else {
                    holder = (ChannelHolder) convertView.getTag();
                }
                bindChannelRow(holder, filteredChannels.get(position));
                return convertView;
            } else {
                VideoHolder holder;
                if (convertView == null || !(convertView.getTag() instanceof VideoHolder)) {
                    convertView = createVideoRow();
                    holder = (VideoHolder) convertView.getTag();
                } else {
                    holder = (VideoHolder) convertView.getTag();
                }
                bindVideoRow(holder, filteredVideos.get(position));
                return convertView;
            }
        }

        private View createVideoRow() {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Dim.dp(4), Dim.dp(6), Dim.dp(4), Dim.dp(6));

            FrameLayout thumbBox = new FrameLayout(activity);
            ImageView thumb = new ImageView(activity);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(withAlpha(ThemeUtils.getDialogTextColor(), 24));
            thumb.setClipToOutline(true);
            thumb.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), THUMBNAIL_RADIUS);
                }
            });
            thumbBox.addView(thumb, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView duration = new TextView(activity);
            duration.setTextSize(10);
            duration.setTypeface(Typeface.DEFAULT_BOLD);
            duration.setTextColor(Color.WHITE);
            duration.setPadding(Dim.dp(5), Dim.dp(1), Dim.dp(5), Dim.dp(1));
            duration.setBackground(CustomDialog.createRoundedBackground(4, 0xCC000000));
            FrameLayout.LayoutParams durLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            durLp.rightMargin = Dim.dp4;
            durLp.bottomMargin = Dim.dp4;
            thumbBox.addView(duration, durLp);

            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(THUMBNAIL_WIDTH, THUMBNAIL_HEIGHT);
            boxLp.rightMargin = Dim.dp10;
            row.addView(thumbBox, boxLp);

            LinearLayout meta = new LinearLayout(activity);
            meta.setOrientation(LinearLayout.VERTICAL);

            TextView title = new TextView(activity);
            title.setTextSize(14);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextColor(ThemeUtils.getDialogTitleColor());
            meta.addView(title);

            TextView sub = new TextView(activity);
            sub.setTextSize(12);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
            meta.addView(sub);

            TextView badge = new TextView(activity);
            badge.setTextSize(11);
            badge.setSingleLine(true);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setTextColor(ThemeUtils.getOkButtonBackgroundColor());
            meta.addView(badge);

            row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView checkBox = new TextView(activity);
            checkBox.setGravity(Gravity.CENTER);
            checkBox.setTextSize(13);
            checkBox.setTypeface(Typeface.DEFAULT_BOLD);
            checkBox.setVisibility(View.GONE);
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(Dim.dp(24), Dim.dp(24));
            cbLp.leftMargin = Dim.dp8;
            row.addView(checkBox, cbLp);

            TextView moreBtn = new TextView(activity);
            moreBtn.setText("⋮");
            moreBtn.setTextSize(18);
            moreBtn.setTypeface(Typeface.DEFAULT_BOLD);
            moreBtn.setGravity(Gravity.CENTER);
            moreBtn.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 200));
            moreBtn.setFocusable(false);
            LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(Dim.dp(32), Dim.dp(36));
            moreLp.leftMargin = Dim.dp4;
            row.addView(moreBtn, moreLp);

            row.setTag(new VideoHolder(thumb, duration, title, sub, badge, checkBox, moreBtn));
            return row;
        }

        private void bindVideoRow(VideoHolder h, TaggedVideo v) {
            bindThumbnail(h.thumbnail, v.thumbnailUrl);
            if (v.lengthText.isEmpty()) {
                h.duration.setVisibility(View.GONE);
            } else {
                h.duration.setText(v.lengthText);
                h.duration.setVisibility(View.VISIBLE);
            }
            h.title.setText(v.title);
            String subText = v.videoInfo.isEmpty() ? v.channelName : v.channelName + " • " + v.videoInfo;
            h.subtitle.setText(subText);

            StringBuilder tagLine = new StringBuilder(v.effectiveCategory);
            if (v.isChannelOverride) {
                tagLine.append(" (Channel)");
            } else if (v.isVideoOverride) {
                tagLine.append(" (Custom)");
            }
            for (String ct : v.customTags) {
                tagLine.append(" • #").append(ct);
            }
            h.badge.setText(tagLine.toString());

            h.moreBtn.setVisibility(multiSelectMode ? View.GONE : View.VISIBLE);
            h.moreBtn.setOnClickListener(btn -> showVideoRowMenu(v));

            if (multiSelectMode) {
                h.checkBox.setVisibility(View.VISIBLE);
                boolean checked = selectedVideoIds.contains(v.videoId);
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                if (checked) {
                    bg.setColor(ThemeUtils.getOkButtonBackgroundColor());
                    h.checkBox.setText("✓");
                    h.checkBox.setTextColor(ThemeUtils.getOkButtonTextColor());
                } else {
                    bg.setColor(Color.TRANSPARENT);
                    bg.setStroke(Dim.dp2, withAlpha(ThemeUtils.getDialogTextColor(), 140));
                    h.checkBox.setText("");
                }
                h.checkBox.setBackground(bg);
            } else {
                h.checkBox.setVisibility(View.GONE);
            }
        }

        private View createChannelRow() {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Dim.dp6, Dim.dp8, Dim.dp6, Dim.dp8);

            TextView avatar = new TextView(activity);
            avatar.setTextSize(16);
            avatar.setTypeface(Typeface.DEFAULT_BOLD);
            avatar.setTextColor(Color.WHITE);
            avatar.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(Dim.dp40, Dim.dp40);
            avLp.rightMargin = Dim.dp12;
            row.addView(avatar, avLp);

            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);

            TextView name = new TextView(activity);
            name.setTextSize(15);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setTextColor(ThemeUtils.getDialogTitleColor());
            col.addView(name);

            TextView detail = new TextView(activity);
            detail.setTextSize(12);
            detail.setSingleLine(true);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            detail.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
            col.addView(detail);

            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView catBtn = createPillButton(activity, "", false);
            catBtn.setFocusable(false);
            row.addView(catBtn);

            row.setTag(new ChannelHolder(avatar, name, detail, catBtn));
            return row;
        }

        private void bindChannelRow(ChannelHolder h, ChannelSummary ch) {
            String letter = ch.channelName.isEmpty() ? "?" : ch.channelName.substring(0, 1).toUpperCase(Locale.ROOT);
            h.avatar.setText(letter);
            int color = CHANNEL_AVATAR_PALETTE[Math.abs(ch.channelKey.hashCode()) % CHANNEL_AVATAR_PALETTE.length];
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(color);
            h.avatar.setBackground(circle);

            h.name.setText(ch.channelName);
            h.detail.setText(ch.videoCount + " videos" + (ch.isManualOverride ? " • Channel locked" : ""));
            h.categoryPill.setText(ch.effectiveCategory);
            updatePillAppearance(h.categoryPill, ch.isManualOverride);
            h.categoryPill.setOnClickListener(v -> showChannelActionDialog(ch));
        }
    }

    private void showCleanupDialog() {
        Snapshot snap = this.snapshot;
        if (snap == null || snap.allVideos.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_playlist_tags_empty"));
            return;
        }
        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle(str("morphe_playlist_tags_cleanup_title"))
                .setMessage(str("morphe_playlist_tags_cleanup_desc"))
                .setCancelButton()
                .build();

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(0, Dim.dp4, 0, Dim.dp8);

        List<TaggedVideo> unavailable = snap.getUnavailableVideos();
        if (!unavailable.isEmpty()) {
            actions.addView(createDialogOptionRow(
                    str("morphe_playlist_tags_clean_unavailable", String.valueOf(unavailable.size())), () -> {
                        dlg.dismiss();
                        showUnavailableCleanupDialog(unavailable);
                    }));
        }

        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_cleanup_first_n"), () -> {
            dlg.dismiss();
            promptBatchRemoveCount(true);
        }));
        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_cleanup_last_n"), () -> {
            dlg.dismiss();
            promptBatchRemoveCount(false);
        }));
        if (!channelsMode && isScopedFilterActive() && !filteredVideos.isEmpty()) {
            final List<TaggedVideo> targets = new java.util.ArrayList<>(filteredVideos);
            actions.addView(createDialogOptionRow(
                    str("morphe_playlist_tags_cleanup_filtered", String.valueOf(targets.size())), () -> {
                        dlg.dismiss();
                        confirmBatchRemove(targets);
                    }));
        }

        dlg.addContent(actions);
        dlg.show();
    }

    private void promptBatchRemoveCount(boolean fromStart) {
        Snapshot snap = this.snapshot;
        if (snap == null || snap.allVideos.isEmpty()) return;

        final EditText input = new EditText(activity);
        input.setHint(str("morphe_playlist_tags_cleanup_count_hint"));
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setTextColor(ThemeUtils.getDialogTextColor());
        input.setHintTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 130));
        input.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp8);

        new CustomDialog.Builder(activity)
                .setTitle(str(fromStart ? "morphe_playlist_tags_cleanup_first_n" : "morphe_playlist_tags_cleanup_last_n"))
                .setEditText(input)
                .setOkButton(str("morphe_playlist_tags_apply"), () -> {
                    String raw = input.getText().toString().trim();
                    if (raw.isEmpty()) return;
                    int count;
                    try {
                        count = Integer.parseInt(raw);
                    } catch (NumberFormatException ignored) {
                        return;
                    }
                    if (count <= 0) return;
                    int total = snap.allVideos.size();
                    int n = Math.min(count, total);
                    List<TaggedVideo> sub = fromStart
                            ? new java.util.ArrayList<>(snap.allVideos.subList(0, n))
                            : new java.util.ArrayList<>(snap.allVideos.subList(total - n, total));
                    confirmBatchRemove(sub);
                })
                .setCancelButton()
                .show();
    }

    private void confirmBatchRemove(List<TaggedVideo> targets) {
        if (targets.isEmpty()) return;
        String label = titleView != null && titleView.getText() != null
                ? titleView.getText().toString()
                : getDefaultPlaylistLabel(playlistId);
        new CustomDialog.Builder(activity)
                .setTitle(str("morphe_playlist_tags_cleanup_title"))
                .setMessage(str("morphe_playlist_tags_cleanup_confirm", String.valueOf(targets.size()), label))
                .setOkButton(str("morphe_playlist_tags_apply"), () -> executeBatchRemove(targets))
                .setCancelButton()
                .show();
    }

    private void executeBatchRemove(List<TaggedVideo> targets) {
        if (AuthUtils.isNotLoggedIn()) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_auth"));
            return;
        }
        Utils.showSnackbarShort(str("morphe_playlist_tags_cleanup_running", String.valueOf(targets.size())));
        Utils.runOnBackgroundThread(() -> {
            try {
                java.util.Map<String, String> headers = AuthUtils.getRequestHeader();
                java.util.Map<String, String> idToSetId = GetPlaylistItemsRequest.fetchVideoIds(playlistId, headers);
                java.util.List<String> setIds = new java.util.ArrayList<>();
                java.util.List<String> fallbackVideoIds = new java.util.ArrayList<>();
                for (TaggedVideo tv : targets) {
                    PlaylistOptimisticRemover.markRemovedSilently(playlistId, tv.videoId);
                    String setId = !tv.setVideoId.isEmpty()
                            ? tv.setVideoId
                            : (idToSetId != null ? idToSetId.get(tv.videoId) : null);
                    if (setId != null && !setId.isEmpty()) {
                        setIds.add(setId);
                    } else if (!tv.videoId.startsWith("__unavail_")) {
                        fallbackVideoIds.add(tv.videoId);
                    }
                }
                int removed = 0;
                final int batchSize = 50;
                for (int i = 0; i < setIds.size(); i += batchSize) {
                    List<String> slice = setIds.subList(i, Math.min(i + batchSize, setIds.size()));
                    if (EditPlaylistRequest.batchRemove(playlistId, slice, null, headers)) {
                        removed += slice.size();
                    }
                }
                for (int i = 0; i < fallbackVideoIds.size(); i += batchSize) {
                    List<String> slice = fallbackVideoIds.subList(i, Math.min(i + batchSize, fallbackVideoIds.size()));
                    if (EditPlaylistRequest.batchRemove(playlistId, null, slice, headers)) {
                        removed += slice.size();
                    }
                }
                List<String> deletedIds = new java.util.ArrayList<>(targets.size());
                for (TaggedVideo tv : targets) deletedIds.add(tv.videoId);
                db.deleteVideosFromCache(playlistId, deletedIds);
                final int finalRemoved = removed;
                Utils.runOnMainThread(() -> {
                    if (finalRemoved > 0) {
                        Utils.showSnackbarShort(str("morphe_playlist_tags_cleanup_done", String.valueOf(finalRemoved)));
                        if (isUiActive()) {
                            exitMultiSelectMode();
                            reloadSnapshotOnMainThread();
                        }
                    } else {
                        Utils.showSnackbarShort(str("morphe_playlist_tags_cleanup_failed"));
                    }
                });
            } catch (Exception ex) {
                Logger.printException(() -> "executeBatchRemove failure", ex);
                Utils.runOnMainThread(() -> Utils.showSnackbarShort(str("morphe_playlist_tags_cleanup_failed")));
            }
        });
    }

    private void showUnavailableCleanupDialog(List<TaggedVideo> unavailable) {
        if (unavailable.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_playlist_tags_none_unavailable"));
            return;
        }
        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle(str("morphe_playlist_tags_clean_unavailable", String.valueOf(unavailable.size())))
                .setCancelButton()
                .build();

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(0, Dim.dp4, 0, Dim.dp8);

        actions.addView(createDialogOptionRow(
                str("morphe_playlist_tags_clean_unavail_all", String.valueOf(unavailable.size())), () -> {
                    dlg.dismiss();
                    confirmBatchRemove(unavailable);
                }));
        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_clean_unavail_n"), () -> {
            dlg.dismiss();
            EditText input = CustomDialog.createEditText(activity);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setHint(str("morphe_playlist_tags_cleanup_count_hint"));
            new CustomDialog.Builder(activity)
                    .setTitle(str("morphe_playlist_tags_clean_unavail_n"))
                    .setEditText(input)
                    .setOkButton(str("morphe_playlist_tags_apply"), () -> {
                        try {
                            int n = Integer.parseInt(input.getText().toString().trim());
                            if (n <= 0) return;
                            int clamped = Math.min(n, unavailable.size());
                            confirmBatchRemove(new java.util.ArrayList<>(unavailable.subList(0, clamped)));
                        } catch (NumberFormatException ignored) {
                        }
                    })
                    .setCancelButton()
                    .show();
        }));
        actions.addView(createDialogOptionRow(str("morphe_playlist_tags_clean_unavail_pick"), () -> {
            dlg.dismiss();
            channelsMode = false;
            expandedGroupName = "Shorts & Status";
            selectedCategory = PlaylistCategorizer.CAT_UNAVAILABLE;
            multiSelectMode = true;
            selectedVideoIds.clear();
            rebuildCategoryChips();
            updateMultiSelectBar();
            applyFilterNow();
        }));
        dlg.addContent(actions);
        dlg.show();
    }

    private void showVideoRowMenu(TaggedVideo v) {
        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle(v.title)
                .setCancelButton()
                .build();

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(0, Dim.dp4, 0, Dim.dp8);

        actions.addView(createDialogOptionRow("Play video", () -> {
            dlg.dismiss();
            dismissSheet();
            String url = "https://www.youtube.com/watch?v=" + v.videoId;
            Utils.runOnMainThreadDelayed(() -> LoadVideoPatch.openUrl(url, false), DIALOG_ANIM_MS);
        }));
        actions.addView(createDialogOptionRow(str("morphe_downloads_title"), () -> {
            dlg.dismiss();
            DownloadsPatch.downloadVideoWithoutAppButton(v.videoId);
        }));
        actions.addView(createDialogOptionRow(str("morphe_queue_play_next"), () -> {
            dlg.dismiss();
            if (AddToQueuePatch.isNativeQueueEnabled()) {
                NativePlaylistQueuePatch.addThumbnailVideo(v.videoId, false);
            } else {
                LocalQueuePatch.add(v.videoId, true);
            }
        }));
        actions.addView(createDialogOptionRow(str("morphe_queue_play_last"), () -> {
            dlg.dismiss();
            if (AddToQueuePatch.isNativeQueueEnabled()) {
                NativePlaylistQueuePatch.addThumbnailVideo(v.videoId, true);
            } else {
                LocalQueuePatch.add(v.videoId, false);
            }
        }));
        actions.addView(createDialogOptionRow(str("morphe_landscape_action_save_watch_later"), () -> {
            dlg.dismiss();
            Utils.runOnBackgroundThread(() -> {
                try {
                    SaveToWatchLaterRequest req = SaveToWatchLaterRequest.fetchRequest(
                            v.videoId, AuthUtils.getRequestHeader());
                    boolean ok = Boolean.TRUE.equals(req.getResult());
                    Utils.runOnMainThread(() -> Utils.showToastShort(ok
                            ? str("morphe_landscape_action_saved_watch_later")
                            : str("morphe_save_to_watch_later_error_toast")));
                } catch (Exception ex) {
                    Utils.runOnMainThread(() -> Utils.showToastShort(str("morphe_save_to_watch_later_error_toast")));
                }
            });
        }));
        actions.addView(createDialogOptionRow("Custom tags / Category", () -> {
            dlg.dismiss();
            showVideoActionDialog(v);
        }));
        if (sortMode == PlaylistTagsDatabase.SORT_DEFAULT) {
            actions.addView(createDialogOptionRow("Move up", () -> {
                dlg.dismiss();
                Utils.runOnBackgroundThread(() -> {
                    db.moveVideoPosition(playlistId, v.videoId, -1);
                    reloadSnapshotOnMainThread();
                });
            }));
            actions.addView(createDialogOptionRow("Move down", () -> {
                dlg.dismiss();
                Utils.runOnBackgroundThread(() -> {
                    db.moveVideoPosition(playlistId, v.videoId, 1);
                    reloadSnapshotOnMainThread();
                });
            }));
        }
        actions.addView(createDialogOptionRow("Remove from playlist", () -> {
            dlg.dismiss();
            executeBatchRemove(Collections.singletonList(v));
        }));
        actions.addView(createDialogOptionRow(str("morphe_landscape_action_copy_link"), () -> {
            dlg.dismiss();
            Utils.setClipboard("https://youtu.be/" + v.videoId);
            Utils.showToastShort(str("morphe_landscape_action_link_copied"));
        }));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(actions);
        dlg.addContent(scroll);
        dlg.show();
    }

    private void addSelectedToQueue() {
        if (selectedVideoIds.isEmpty()) return;
        List<String> ids = new ArrayList<>(selectedVideoIds);
        for (String vid : ids) {
            if (AddToQueuePatch.isNativeQueueEnabled()) {
                NativePlaylistQueuePatch.addThumbnailVideo(vid, true);
            } else {
                LocalQueuePatch.add(vid, false);
            }
        }
        Utils.showToastShort("Added " + ids.size() + " videos to queue");
        exitMultiSelectMode();
    }

    private void addCustomTagToSelected() {
        if (selectedVideoIds.isEmpty()) return;
        EditText input = new EditText(activity);
        input.setHint("Tag name (e.g. queue)");
        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle("Tag " + selectedVideoIds.size() + " selected videos")
                .setEditText(input)
                .setOkButton(() -> {
                    String tag = input.getText().toString().trim();
                    if (tag.isEmpty()) return;
                    List<String> ids = new ArrayList<>(selectedVideoIds);
                    Utils.runOnBackgroundThread(() -> {
                        Snapshot currentSnap = this.snapshot;
                        for (String vid : ids) {
                            List<String> nextTags = new ArrayList<>();
                            if (currentSnap != null) {
                                for (TaggedVideo tv : currentSnap.allVideos) {
                                    if (vid.equals(tv.videoId)) {
                                        nextTags.addAll(tv.customTags);
                                        break;
                                    }
                                }
                            }
                            boolean exists = false;
                            for (String t : nextTags) {
                                if (t.equalsIgnoreCase(tag)) {
                                    exists = true;
                                    break;
                                }
                            }
                            if (!exists) nextTags.add(tag);
                            db.setVideoCustomTags(vid, nextTags);
                        }
                        reloadSnapshotOnMainThread();
                        Utils.runOnMainThread(() -> {
                            Utils.showToastShort("Tagged " + ids.size() + " videos as #" + tag);
                            exitMultiSelectMode();
                        });
                    });
                })
                .setCancelButton()
                .build();
        dlg.show();
    }

    private void showChannelRulesDialog() {
        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle("Custom Tag Channel Rules")
                .setMessage("Videos from matching channels automatically get the custom tag while keeping their topic tag.")
                .setCancelButton()
                .build();

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(0, Dim.dp4, 0, Dim.dp8);

        container.addView(createDialogOptionRow("+ Add channel auto-tag rule (e.g. queue)", () -> {
            dlg.dismiss();
            promptAddChannelRule();
        }));
        container.addView(createDialogOptionRow("Re-tag all videos now", () -> {
            dlg.dismiss();
            Utils.runOnBackgroundThread(() -> {
                db.reclassifyAll();
                reloadSnapshotOnMainThread();
                Utils.runOnMainThread(() -> Utils.showToastShort("Re-categorized all videos"));
            });
        }));

        List<ChannelTagRule> rules = db.getChannelTagRules();
        for (ChannelTagRule rule : rules) {
            container.addView(createDialogOptionRow(
                    "#" + rule.tagName + " ← \"" + rule.channelPattern + "\"  (tap to remove)",
                    () -> {
                        dlg.dismiss();
                        Utils.runOnBackgroundThread(() -> {
                            db.removeChannelTagRule(rule.tagName, rule.channelPattern);
                            reloadSnapshotOnMainThread();
                        });
                    }));
        }

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(container);
        dlg.addContent(scroll);
        dlg.show();
    }

    private void promptAddChannelRule() {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(0, Dim.dp4, 0, Dim.dp4);

        EditText tagInput = new EditText(activity);
        tagInput.setHint("Custom tag name (e.g. queue)");
        form.addView(tagInput);

        EditText channelsInput = new EditText(activity);
        channelsInput.setHint("Channel names (comma-separated, e.g. ankit bolt, apni pathshala, mohitverse)");
        form.addView(channelsInput);

        CustomDialog dlg = new CustomDialog.Builder(activity)
                .setTitle("New Channel Auto-Tag Rule")
                .setOkButton(() -> {
                    String tag = tagInput.getText().toString().trim();
                    String rawChannels = channelsInput.getText().toString().trim();
                    if (tag.isEmpty() || rawChannels.isEmpty()) return;
                    Utils.runOnBackgroundThread(() -> {
                        for (String part : rawChannels.split(",")) {
                            String pat = part.trim();
                            if (!pat.isEmpty()) {
                                db.addChannelTagRule(tag, pat);
                            }
                        }
                        reloadSnapshotOnMainThread();
                        Utils.runOnMainThread(() -> Utils.showToastShort("Saved #" + tag + " channel rule"));
                    });
                })
                .setCancelButton()
                .build();
        dlg.addContent(form);
        dlg.show();
    }

    private static final class VideoHolder {
        final ImageView thumbnail;
        final TextView duration;
        final TextView title;
        final TextView subtitle;
        final TextView badge;
        final TextView checkBox;
        final TextView moreBtn;

        VideoHolder(ImageView thumbnail, TextView duration, TextView title,
                    TextView subtitle, TextView badge, TextView checkBox, TextView moreBtn) {
            this.thumbnail = thumbnail;
            this.duration = duration;
            this.title = title;
            this.subtitle = subtitle;
            this.badge = badge;
            this.checkBox = checkBox;
            this.moreBtn = moreBtn;
        }
    }

    private static final class ChannelHolder {
        final TextView avatar;
        final TextView name;
        final TextView detail;
        final TextView categoryPill;

        ChannelHolder(TextView avatar, TextView name, TextView detail, TextView categoryPill) {
            this.avatar = avatar;
            this.name = name;
            this.detail = detail;
            this.categoryPill = categoryPill;
        }
    }
}
