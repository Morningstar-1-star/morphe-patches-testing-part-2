/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.commenttags;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Pair;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex.CommentItem;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex.SessionSnapshot;
import app.morphe.extension.youtube.patches.commenttags.CommentTagsIndex.WordStat;
import app.morphe.extension.youtube.patches.notifications.CommentRepliesSheet;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Non-destructive bottom-sheet explorer showing the top most-discussed words in loaded comments,
 * smart filters (Questions / Timestamps), and instant client-side comment search without modifying
 * or reparenting YouTube's panel header hierarchy.
 */
public final class CommentTagsSheet {

    private static final int DIALOG_ANIM_MS = 260;
    private static final int MAX_TOP_WORDS = 35;

    private static WeakReference<CommentTagsSheet> activeSheetRef = new WeakReference<>(null);

    public static void show(@NonNull Context context,
                            @NonNull String videoId,
                            @NonNull String currentPanelFilter,
                            @NonNull Consumer<String> onApplyPanelFilter) {
        try {
            Activity owner = unwrapActivity(context);
            if (owner != null && (owner.isFinishing() || owner.isDestroyed())) {
                return;
            }
            CommentTagsSheet existing = activeSheetRef.get();
            if (existing != null && existing.dialog.isShowing()) {
                existing.dialog.dismissImmediately();
            }
            CommentTagsSheet sheet = new CommentTagsSheet(
                    context, owner, videoId, currentPanelFilter, onApplyPanelFilter);
            activeSheetRef = new WeakReference<>(sheet);
            sheet.dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "CommentTagsSheet show failure", ex);
        }
    }

    @Nullable
    private static Activity unwrapActivity(Context context) {
        Context cur = context;
        while (cur instanceof ContextWrapper wrapper) {
            if (cur instanceof Activity act) {
                return act;
            }
            cur = wrapper.getBaseContext();
        }
        return null;
    }

    private final Context context;
    private final String videoId;
    private final Consumer<String> onApplyPanelFilter;
    private final SheetBottomDialog.SlideDialog dialog;
    private SessionSnapshot snapshot;

    private final TextView subtitleView;
    private final LinearLayout quickChipsRow;
    private final LinearLayout wordChipsRow;
    private final TextView applyPanelBtn;
    private final TextView emptyView;
    private final CommentsAdapter adapter;
    private final CommentTagsIndex.VideoListener syncListener;

    private List<CommentItem> filteredComments = Collections.emptyList();
    private String searchQuery = "";
    private String selectedWord = "";
    private int quickFilter = CommentTagsIndex.FILTER_ALL;

    private CommentTagsSheet(Context context,
                             @Nullable Activity owner,
                             String videoId,
                             String currentPanelFilter,
                             Consumer<String> onApplyPanelFilter) {
        this.context = context;
        this.videoId = videoId;
        this.onApplyPanelFilter = onApplyPanelFilter;
        this.snapshot = CommentTagsIndex.getInstance().snapshot(videoId, MAX_TOP_WORDS);

        SheetBottomDialog.DraggableLinearLayout mainLayout = SheetBottomDialog.createMainLayout(context, null);
        mainLayout.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp12);

        // Top drag handle pill
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(Dim.dp(3));
        handleBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 60));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Dim.dp8;
        mainLayout.addView(handle, handleLp);

        // Header row
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(context);
        titleView.setText(str("morphe_comment_tags_sheet_title"));
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(ThemeUtils.getDialogTitleColor());
        titleCol.addView(titleView);

        subtitleView = new TextView(context);
        updateSubtitleText();
        subtitleView.setTextSize(12);
        subtitleView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
        titleCol.addView(subtitleView);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView syncBtn = createPill("Sync", false);
        syncBtn.setOnClickListener(v -> {
            CommentTagsSyncService.triggerForVideoIfEnabled(videoId, true);
            updateSubtitleText();
        });
        headerRow.addView(syncBtn, marginRight(Dim.dp(6)));

        if (Settings.COMMENT_REPLIES_INBOX.get()) {
            TextView repliesBtn = createPill(str("morphe_comment_replies_short_button"), false);
            repliesBtn.setOnClickListener(v -> {
                dismissSheet();
                CommentRepliesSheet.show(context);
            });
            headerRow.addView(repliesBtn, marginRight(Dim.dp(6)));
        }

        if (currentPanelFilter != null && !currentPanelFilter.isEmpty()) {
            TextView clearPanelBtn = createPill(str("morphe_comment_search_clear"), false);
            clearPanelBtn.setOnClickListener(v -> {
                dismissSheet();
                onApplyPanelFilter.accept("");
            });
            headerRow.addView(clearPanelBtn, marginRight(Dim.dp(6)));
        }

        TextView closeBtn = createPill("✕", false);
        closeBtn.setOnClickListener(v -> dismissSheet());
        headerRow.addView(closeBtn);
        mainLayout.addView(headerRow);

        // Instant filter bar across loaded comments
        EditText searchBar = CustomDialog.createSearchBar(
                context,
                str("morphe_comment_tags_search_hint"),
                q -> {
                    searchQuery = q == null ? "" : q;
                    applyFilter();
                }
        );
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.topMargin = Dim.dp8;
        searchLp.bottomMargin = Dim.dp8;
        mainLayout.addView(searchBar, searchLp);

        // Quick smart filter chips (All / Questions / Timestamps)
        HorizontalScrollView quickScroll = new HorizontalScrollView(context);
        quickScroll.setHorizontalScrollBarEnabled(false);
        quickChipsRow = new LinearLayout(context);
        quickChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        quickScroll.addView(quickChipsRow);
        LinearLayout.LayoutParams quickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        quickLp.bottomMargin = Dim.dp6;
        mainLayout.addView(quickScroll, quickLp);

        // Top Word Tags horizontal chips
        HorizontalScrollView wordsScroll = new HorizontalScrollView(context);
        wordsScroll.setHorizontalScrollBarEnabled(false);
        wordChipsRow = new LinearLayout(context);
        wordChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        wordsScroll.addView(wordChipsRow);
        LinearLayout.LayoutParams wordsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wordsLp.bottomMargin = Dim.dp8;
        mainLayout.addView(wordsScroll, wordsLp);

        // Apply current word/query directly to YouTube's comment panel
        applyPanelBtn = createPill("", true);
        applyPanelBtn.setGravity(Gravity.CENTER);
        applyPanelBtn.setVisibility(View.GONE);
        applyPanelBtn.setOnClickListener(v -> {
            String target = buildPanelFilterQuery();
            dismissSheet();
            onApplyPanelFilter.accept(target);
        });
        LinearLayout.LayoutParams applyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        applyLp.bottomMargin = Dim.dp8;
        mainLayout.addView(applyPanelBtn, applyLp);

        // Recycled ListView of matching comments
        FrameLayout listFrame = new FrameLayout(context);
        ListView listView = new ListView(context);
        listView.setDivider(null);
        listView.setDividerHeight(Dim.dp(6));
        adapter = new CommentsAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < filteredComments.size()) {
                showCommentDetailDialog(filteredComments.get(pos));
            }
        });
        listFrame.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(context);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setTextSize(14);
        emptyView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
        emptyView.setPadding(Dim.dp20, Dim.dp20, Dim.dp20, Dim.dp20);
        emptyView.setVisibility(View.GONE);
        listFrame.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mainLayout.addView(listFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(52)));

        syncListener = updatedVideoId -> {
            if (videoId.equals(updatedVideoId)) {
                Utils.runOnMainThreadNowOrLater(this::reloadSnapshot);
            }
        };
        CommentTagsIndex.getInstance().addListener(syncListener);

        dialog = SheetBottomDialog.createSlideDialog(context, mainLayout, DIALOG_ANIM_MS);
        if (owner != null) {
            dialog.setOwnerActivity(owner);
            Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityDestroyed(@NonNull Activity a) {
                    if (a == owner && dialog.isShowing()) {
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
            dialog.setOnShowListener(d -> owner.getApplication().registerActivityLifecycleCallbacks(lifecycle));
            dialog.setOnDismissListener(d -> {
                CommentTagsIndex.getInstance().removeListener(syncListener);
                owner.getApplication().unregisterActivityLifecycleCallbacks(lifecycle);
            });
        } else {
            dialog.setOnDismissListener(d -> CommentTagsIndex.getInstance().removeListener(syncListener));
        }

        rebuildQuickChips();
        rebuildWordChips();
        applyFilter();
        if (snapshot.totalComments < 20) {
            CommentTagsSyncService.triggerForVideoIfEnabled(videoId, false);
            updateSubtitleText();
        }
    }

    private void reloadSnapshot() {
        if (!dialog.isShowing()) {
            return;
        }
        snapshot = CommentTagsIndex.getInstance().snapshot(videoId, MAX_TOP_WORDS);
        updateSubtitleText();
        rebuildQuickChips();
        rebuildWordChips();
        applyFilter();
    }

    private void updateSubtitleText() {
        if (subtitleView == null) {
            return;
        }
        if (snapshot.totalComments == 0) {
            subtitleView.setText(CommentTagsSyncService.isSyncing(videoId)
                    ? "Auto-syncing comments..."
                    : str("morphe_comment_tags_none_loaded"));
        } else {
            String base = str("morphe_comment_tags_loaded_count",
                    String.valueOf(snapshot.totalComments),
                    String.valueOf(snapshot.topWords.size()));
            subtitleView.setText(CommentTagsSyncService.isSyncing(videoId) ? base + " • Syncing..." : base);
        }
    }

    private void dismissSheet() {
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void rebuildQuickChips() {
        quickChipsRow.removeAllViews();
        addQuickChip(str("morphe_comment_tags_filter_all") + " (" + snapshot.totalComments + ")",
                CommentTagsIndex.FILTER_ALL);
        if (snapshot.questionCount > 0) {
            addQuickChip(str("morphe_comment_tags_filter_questions") + " (" + snapshot.questionCount + ")",
                    CommentTagsIndex.FILTER_QUESTIONS);
        }
        if (snapshot.timestampCount > 0) {
            addQuickChip(str("morphe_comment_tags_filter_timestamps") + " (" + snapshot.timestampCount + ")",
                    CommentTagsIndex.FILTER_TIMESTAMPS);
        }
    }

    private void addQuickChip(String label, int mode) {
        TextView chip = createPill(label, quickFilter == mode);
        chip.setOnClickListener(v -> {
            quickFilter = mode;
            rebuildQuickChips();
            applyFilter();
        });
        quickChipsRow.addView(chip, marginRight(Dim.dp(6)));
    }

    private void rebuildWordChips() {
        wordChipsRow.removeAllViews();
        for (WordStat stat : snapshot.topWords) {
            boolean selected = stat.word.equals(selectedWord);
            TextView chip = createPill("#" + stat.word + " (" + stat.count + ")", selected);
            chip.setOnClickListener(v -> {
                selectedWord = selected ? "" : stat.word;
                rebuildWordChips();
                applyFilter();
            });
            wordChipsRow.addView(chip, marginRight(Dim.dp(6)));
        }
    }

    private void applyFilter() {
        filteredComments = snapshot.filter(searchQuery, selectedWord, quickFilter);
        adapter.notifyDataSetChanged();

        String panelTarget = buildPanelFilterQuery();
        if (panelTarget.isEmpty()) {
            applyPanelBtn.setVisibility(View.GONE);
        } else {
            applyPanelBtn.setText(str("morphe_comment_tags_apply_panel", panelTarget));
            applyPanelBtn.setVisibility(View.VISIBLE);
        }

        if (filteredComments.isEmpty()) {
            emptyView.setText(snapshot.totalComments == 0
                    ? str("morphe_comment_tags_scroll_tip")
                    : str("morphe_comment_tags_no_matches"));
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
    }

    private String buildPanelFilterQuery() {
        String q = searchQuery == null ? "" : searchQuery.trim();
        if (!selectedWord.isEmpty() && !q.isEmpty()) {
            return selectedWord + " " + q;
        }
        return !selectedWord.isEmpty() ? selectedWord : q;
    }

    private void showCommentDetailDialog(CommentItem item) {
        String title = item.author.isEmpty() ? str("morphe_comment_tags_sheet_title") : item.author;
        new CustomDialog.Builder(context)
                .setTitle(title)
                .setMessage(item.body)
                .setOkButton(str("morphe_comment_tags_copy"), () -> {
                    Utils.setClipboard(item.body);
                    Utils.showSnackbarShort(str("morphe_comment_tags_copied"));
                })
                .setCancelButton()
                .show();
    }

    private TextView createPill(String text, boolean selected) {
        TextView btn = new TextView(context);
        btn.setText(text);
        btn.setTextSize(12);
        btn.setSingleLine(true);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(Dim.dp10, Dim.dp6, Dim.dp10, Dim.dp6);
        int bg = selected
                ? ThemeUtils.getOkButtonBackgroundColor()
                : ThemeUtils.getCancelOrNeutralButtonBackgroundColor();
        int fg = selected
                ? ThemeUtils.getOkButtonTextColor()
                : ThemeUtils.getCancelOrNeutralButtonTextColor();
        btn.setBackground(CustomDialog.createRoundedBackground(16, bg));
        btn.setTextColor(fg);
        return btn;
    }

    private static LinearLayout.LayoutParams marginRight(int rightPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = rightPx;
        return lp;
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private final class CommentsAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return filteredComments.size();
        }

        @Override
        public Object getItem(int position) {
            return filteredComments.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp8);
                row.setBackground(CustomDialog.createRoundedBackground(10,
                        withAlpha(ThemeUtils.getDialogTextColor(), 14)));

                TextView author = new TextView(context);
                author.setTextSize(12);
                author.setTypeface(Typeface.DEFAULT_BOLD);
                author.setSingleLine(true);
                author.setEllipsize(TextUtils.TruncateAt.END);
                author.setTextColor(ThemeUtils.getDialogTitleColor());
                row.addView(author);

                TextView body = new TextView(context);
                body.setTextSize(13.5f);
                body.setMaxLines(4);
                body.setEllipsize(TextUtils.TruncateAt.END);
                body.setTextColor(ThemeUtils.getDialogTextColor());
                LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                bodyLp.topMargin = Dim.dp2;
                row.addView(body, bodyLp);

                holder = new RowHolder(author, body);
                row.setTag(holder);
                convertView = row;
            } else {
                holder = (RowHolder) convertView.getTag();
            }

            CommentItem item = filteredComments.get(position);
            if (item.author.isEmpty()) {
                holder.author.setVisibility(View.GONE);
            } else {
                holder.author.setText(item.author);
                holder.author.setVisibility(View.VISIBLE);
            }
            holder.body.setText(item.body);
            return convertView;
        }
    }

    private static final class RowHolder {
        final TextView author;
        final TextView body;

        RowHolder(TextView author, TextView body) {
            this.author = author;
            this.body = body;
        }
    }
}
