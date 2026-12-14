/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.comments;

import static app.morphe.extension.shared.StringRef.str;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.niconicocomments.TimedComments.RichComment;
import app.morphe.extension.youtube.niconicocomments.YouTubeChatSource;
import app.morphe.extension.youtube.niconicocomments.YouTubeChatSource.TimedCommentsResult;
import app.morphe.extension.youtube.patches.VideoInformation;

/**
 * Interactive Timed Comments bottom sheet with a comment-density timeline seekbar
 * and live playback synchronization.
 */
public final class TimedCommentsSheet {

    private static final long ACTIVE_WINDOW_MS = 4_000L;
    private static final long SYNC_INTERVAL_MS = 400L;
    private static final int MAX_PAGES = 12;

    private static WeakReference<TimedCommentsSheet> activeRef = new WeakReference<>(null);

    private final Context context;
    private final String videoId;
    private final SheetBottomDialog.SlideDialog dialog;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextView statusPill;
    private final TimedSeekbarView seekbarView;
    private final ProgressBar loadingBar;
    private final TextView emptyView;
    private final ListView listView;
    private final CommentAdapter adapter;

    private List<RichComment> comments = new ArrayList<>();
    private long videoLengthMs;
    private long currentVideoTimeMs;
    private boolean autoScrollEnabled = true;
    private boolean userTouchingList = false;
    private int lastHighlightedPosition = -1;
    private boolean dismissed = false;

    private final Runnable syncRunnable = new Runnable() {
        @Override
        public void run() {
            if (dismissed || !dialog.isShowing()) return;
            updatePlaybackSync();
            handler.postDelayed(this, SYNC_INTERVAL_MS);
        }
    };

    public static void show(@NonNull Context context, @NonNull String videoId) {
        try {
            Activity owner = unwrapActivity(context);
            if (owner != null && (owner.isFinishing() || owner.isDestroyed())) {
                return;
            }
            TimedCommentsSheet existing = activeRef.get();
            if (existing != null && existing.dialog.isShowing()) {
                existing.dialog.dismissImmediately();
            }
            TimedCommentsSheet sheet = new TimedCommentsSheet(context, videoId);
            activeRef = new WeakReference<>(sheet);
            sheet.dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "TimedCommentsSheet show failure", ex);
        }
    }

    @Nullable
    private static Activity unwrapActivity(Context context) {
        Context cur = context;
        while (cur instanceof ContextWrapper wrapper) {
            if (cur instanceof Activity act) return act;
            cur = wrapper.getBaseContext();
        }
        return null;
    }

    private TimedCommentsSheet(@NonNull Context context, @NonNull String videoId) {
        this.context = context;
        this.videoId = videoId;
        this.videoLengthMs = Math.max(0L, VideoInformation.getVideoLength());
        this.currentVideoTimeMs = Math.max(0L, VideoInformation.getVideoTime());

        int bgColor = ThemeUtils.getAppBackgroundColor();
        int fgColor = ThemeUtils.getAppForegroundColor();
        int subtleFg = withAlpha(fgColor, 0.65f);
        boolean darkTheme = Color.luminance(bgColor) < 0.5f;
        int cardBg = darkTheme ? 0xFF1F1F1F : 0xFFF2F2F2;

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Dim.dp16, Dim.dp12, Dim.dp16, Dim.dp16);

        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(bgColor);
        sheetBg.setCornerRadii(new float[]{
                Dim.dp16, Dim.dp16, Dim.dp16, Dim.dp16, 0, 0, 0, 0
        });
        root.setBackground(sheetBg);

        // Drag handle
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(withAlpha(fgColor, 0.28f));
        handleBg.setCornerRadius(Dim.dp4);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp4);
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Dim.dp12;
        root.addView(handle, handleLp);

        // Header row
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(context);
        title.setText(str("morphe_timed_comments_title"));
        title.setTextColor(fgColor);
        title.setTextSize(18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleLp);

        statusPill = new TextView(context);
        statusPill.setTextColor(fgColor);
        statusPill.setTextSize(12f);
        statusPill.setPadding(Dim.dp10, Dim.dp4, Dim.dp10, Dim.dp4);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(cardBg);
        pillBg.setCornerRadius(Dim.dp12);
        statusPill.setBackground(pillBg);
        statusPill.setOnClickListener(v -> {
            autoScrollEnabled = true;
            updatePlaybackSync();
            scrollToClosestComment(currentVideoTimeMs, true);
        });
        header.addView(statusPill);
        root.addView(header);

        // Interactive comment-density timeline seekbar
        seekbarView = new TimedSeekbarView(context, fgColor, targetMs -> {
            VideoInformation.seekTo(targetMs);
            currentVideoTimeMs = targetMs;
            autoScrollEnabled = true;
            updatePlaybackSync();
            scrollToClosestComment(targetMs, true);
        });
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.dp(46));
        seekLp.topMargin = Dim.dp10;
        seekLp.bottomMargin = Dim.dp8;
        root.addView(seekbarView, seekLp);

        loadingBar = new ProgressBar(context);
        LinearLayout.LayoutParams loadLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        loadLp.gravity = Gravity.CENTER_HORIZONTAL;
        loadLp.topMargin = Dim.dp16;
        loadLp.bottomMargin = Dim.dp16;
        root.addView(loadingBar, loadLp);

        emptyView = new TextView(context);
        emptyView.setTextColor(subtleFg);
        emptyView.setTextSize(14f);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(Dim.dp16, Dim.dp(24), Dim.dp16, Dim.dp(24));
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        adapter = new CommentAdapter(context, fgColor, subtleFg, cardBg);
        listView = new ListView(context);
        listView.setDivider(null);
        listView.setDividerHeight(Dim.dp8);
        listView.setAdapter(adapter);
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == SCROLL_STATE_TOUCH_SCROLL) {
                    userTouchingList = true;
                    autoScrollEnabled = false;
                    updateStatusPill();
                } else if (scrollState == SCROLL_STATE_IDLE) {
                    userTouchingList = false;
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
            }
        });
        int listHeight = (int) (context.getResources().getDisplayMetrics().heightPixels * 0.45f);
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

        dialog = SheetBottomDialog.createSlideDialog(context, root, 240);
        dialog.setOnDismissListener(d -> {
            dismissed = true;
            handler.removeCallbacks(syncRunnable);
        });

        updateStatusPill();
        loadComments();
        handler.postDelayed(syncRunnable, SYNC_INTERVAL_MS);
    }

    private void loadComments() {
        Utils.runOnBackgroundThread(() -> {
            TimedCommentsResult result = YouTubeChatSource.fetchTimedComments(videoId, MAX_PAGES);
            Utils.runOnMainThread(() -> {
                if (dismissed) return;
                loadingBar.setVisibility(View.GONE);
                if (result.videoLengthMs > 0) {
                    videoLengthMs = result.videoLengthMs;
                }
                if (result.comments.isEmpty()) {
                    emptyView.setText(result.error != null
                            ? str("morphe_timed_comments_error")
                            : str("morphe_timed_comments_empty"));
                    emptyView.setVisibility(View.VISIBLE);
                    listView.setVisibility(View.GONE);
                } else {
                    comments = result.comments;
                    emptyView.setVisibility(View.GONE);
                    listView.setVisibility(View.VISIBLE);
                    seekbarView.setData(comments, videoLengthMs);
                    adapter.clear();
                    adapter.addAll(comments);
                    adapter.notifyDataSetChanged();
                    updatePlaybackSync();
                    scrollToClosestComment(currentVideoTimeMs, false);
                }
            });
        });
    }

    private void updatePlaybackSync() {
        long time = Math.max(0L, VideoInformation.getVideoTime());
        long len = VideoInformation.getVideoLength();
        if (len > 0) videoLengthMs = len;
        currentVideoTimeMs = time;

        seekbarView.setPlaybackPosition(time, videoLengthMs);
        updateStatusPill();

        if (!comments.isEmpty()) {
            int activePos = findClosestCommentIndex(time);
            if (activePos != lastHighlightedPosition) {
                lastHighlightedPosition = activePos;
                adapter.notifyDataSetChanged();
            }
            if (autoScrollEnabled && !userTouchingList && activePos >= 0) {
                scrollToPositionSmoothly(activePos);
            }
        }
    }

    private void updateStatusPill() {
        if (!autoScrollEnabled) {
            statusPill.setText(str("morphe_timed_comments_resume_sync"));
            return;
        }
        String timeStr = formatTime(currentVideoTimeMs);
        RichComment next = findNextComment(currentVideoTimeMs);
        if (next != null && Math.abs(next.timeMs - currentVideoTimeMs) > ACTIVE_WINDOW_MS) {
            statusPill.setText(str("morphe_timed_comments_next_at", formatTime(next.timeMs)));
        } else {
            statusPill.setText(str("morphe_timed_comments_live", timeStr));
        }
    }

    @Nullable
    private RichComment findNextComment(long timeMs) {
        for (RichComment c : comments) {
            if (c.timeMs >= timeMs - ACTIVE_WINDOW_MS) {
                return c;
            }
        }
        return null;
    }

    private int findClosestCommentIndex(long timeMs) {
        if (comments.isEmpty()) return -1;
        int bestIdx = 0;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < comments.size(); i++) {
            long diff = Math.abs(comments.get(i).timeMs - timeMs);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
            if (comments.get(i).timeMs > timeMs + ACTIVE_WINDOW_MS && bestDiff <= ACTIVE_WINDOW_MS) {
                break;
            }
        }
        return bestIdx;
    }

    private void scrollToClosestComment(long timeMs, boolean smooth) {
        int idx = findClosestCommentIndex(timeMs);
        if (idx < 0) return;
        if (smooth) {
            scrollToPositionSmoothly(idx);
        } else {
            listView.setSelection(idx);
        }
    }

    private void scrollToPositionSmoothly(int pos) {
        int first = listView.getFirstVisiblePosition();
        int last = listView.getLastVisiblePosition();
        if (pos < first || pos > last) {
            listView.smoothScrollToPositionFromTop(pos, Dim.dp16, 220);
        }
    }

    private static String formatTime(long timeMs) {
        long totalSec = Math.max(0L, timeMs / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        }
        return String.format(Locale.US, "%d:%02d", mins, secs);
    }

    private static int withAlpha(int color, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(Color.alpha(color) * alpha)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private final class CommentAdapter extends ArrayAdapter<RichComment> {
        private final int fgColor;
        private final int subtleFg;
        private final int cardBg;

        CommentAdapter(Context context, int fgColor, int subtleFg, int cardBg) {
            super(context, 0);
            this.fgColor = fgColor;
            this.subtleFg = subtleFg;
            this.cardBg = cardBg;
        }

        @NonNull
        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            RowHolder holder;
            if (convertView == null) {
                LinearLayout card = new LinearLayout(getContext());
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp10);

                LinearLayout top = new LinearLayout(getContext());
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);

                TextView timeBadge = new TextView(getContext());
                timeBadge.setTextColor(Color.WHITE);
                timeBadge.setTextSize(11.5f);
                timeBadge.setTypeface(Typeface.DEFAULT_BOLD);
                timeBadge.setPadding(Dim.dp8, Dim.dp2, Dim.dp8, Dim.dp2);
                GradientDrawable badgeBg = new GradientDrawable();
                badgeBg.setColor(0xFF3EA6FF);
                badgeBg.setCornerRadius(Dim.dp6);
                timeBadge.setBackground(badgeBg);
                top.addView(timeBadge);

                TextView author = new TextView(getContext());
                author.setTextColor(subtleFg);
                author.setTextSize(12f);
                author.setSingleLine(true);
                author.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams authorLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                authorLp.setMarginStart(Dim.dp8);
                top.addView(author, authorLp);

                TextView likes = new TextView(getContext());
                likes.setTextColor(subtleFg);
                likes.setTextSize(11.5f);
                top.addView(likes);

                card.addView(top);

                TextView body = new TextView(getContext());
                body.setTextColor(fgColor);
                body.setTextSize(14f);
                LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                bodyLp.topMargin = Dim.dp6;
                card.addView(body, bodyLp);

                holder = new RowHolder(card, timeBadge, author, likes, body);
                card.setTag(holder);
                convertView = card;
            } else {
                holder = (RowHolder) convertView.getTag();
            }

            RichComment item = getItem(position);
            if (item != null) {
                holder.timeBadge.setText(formatTime(item.timeMs));
                holder.author.setText(item.author.isEmpty() ? "Comment" : item.author);
                holder.likes.setText(item.likeCount.isEmpty() ? "" : "👍 " + item.likeCount);
                holder.body.setText(item.text);

                boolean active = Math.abs(currentVideoTimeMs - item.timeMs) <= ACTIVE_WINDOW_MS;
                boolean darkTheme = Color.luminance(ThemeUtils.getAppBackgroundColor()) < 0.5f;
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(active ? (darkTheme ? 0xFF283546 : 0xFFE3F0FF) : cardBg);
                bg.setCornerRadius(Dim.dp10);
                if (active) {
                    bg.setStroke(Dim.dp1, 0xFF3EA6FF);
                }
                holder.card.setBackground(bg);

                View.OnClickListener seekClick = v -> {
                    VideoInformation.seekTo(item.timeMs);
                    currentVideoTimeMs = item.timeMs;
                    autoScrollEnabled = true;
                    updatePlaybackSync();
                };
                holder.timeBadge.setOnClickListener(seekClick);
                holder.card.setOnClickListener(seekClick);
            }
            return convertView;
        }
    }

    private static final class RowHolder {
        final LinearLayout card;
        final TextView timeBadge;
        final TextView author;
        final TextView likes;
        final TextView body;

        RowHolder(LinearLayout card, TextView timeBadge, TextView author, TextView likes, TextView body) {
            this.card = card;
            this.timeBadge = timeBadge;
            this.author = author;
            this.likes = likes;
            this.body = body;
        }
    }

    private interface OnSeekListener {
        void onSeek(long targetMs);
    }

    /**
     * Custom interactive timeline bar showing comment density dots and live playback progress.
     */
    private static final class TimedSeekbarView extends View {
        private static final int BUCKET_COUNT = 48;

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final int[] buckets = new int[BUCKET_COUNT];
        private int maxBucket = 1;
        private long durationMs = 0L;
        private long positionMs = 0L;
        private final OnSeekListener onSeekListener;

        TimedSeekbarView(Context context, int fgColor, OnSeekListener listener) {
            super(context);
            this.onSeekListener = listener;
            trackPaint.setColor(withAlpha(fgColor, 0.2f));
            progressPaint.setColor(0xFF3EA6FF);
            dotPaint.setColor(withAlpha(fgColor, 0.7f));
            thumbPaint.setColor(0xFF3EA6FF);
            labelPaint.setColor(withAlpha(fgColor, 0.65f));
            labelPaint.setTextSize(Dim.dp10);
        }

        void setData(List<RichComment> comments, long durationMs) {
            this.durationMs = Math.max(0L, durationMs);
            for (int i = 0; i < BUCKET_COUNT; i++) buckets[i] = 0;
            maxBucket = 1;
            if (this.durationMs > 0 && comments != null) {
                for (RichComment c : comments) {
                    int b = (int) ((c.timeMs * (BUCKET_COUNT - 1)) / this.durationMs);
                    b = Math.max(0, Math.min(BUCKET_COUNT - 1, b));
                    buckets[b]++;
                    if (buckets[b] > maxBucket) maxBucket = buckets[b];
                }
            }
            invalidate();
        }

        void setPlaybackPosition(long positionMs, long durationMs) {
            this.positionMs = Math.max(0L, positionMs);
            if (durationMs > 0) this.durationMs = durationMs;
            invalidate();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float padX = Dim.dp8;
            float usableW = Math.max(1f, w - padX * 2f);
            float trackY = h * 0.48f;
            float trackH = Dim.dp4;

            trackRect.set(padX, trackY - trackH / 2f, padX + usableW, trackY + trackH / 2f);
            canvas.drawRoundRect(trackRect, trackH / 2f, trackH / 2f, trackPaint);

            // Comment density dots above the track
            for (int i = 0; i < BUCKET_COUNT; i++) {
                if (buckets[i] <= 0) continue;
                float cx = padX + (i / (float) (BUCKET_COUNT - 1)) * usableW;
                float ratio = buckets[i] / (float) maxBucket;
                float radius = Dim.dp2 + ratio * Dim.dp(3);
                dotPaint.setAlpha((int) (120 + ratio * 135));
                canvas.drawCircle(cx, trackY - Dim.dp(9), radius, dotPaint);
            }

            if (durationMs > 0) {
                float frac = Math.max(0f, Math.min(1f, positionMs / (float) durationMs));
                float fillX = padX + frac * usableW;
                RectF prog = new RectF(padX, trackRect.top, fillX, trackRect.bottom);
                canvas.drawRoundRect(prog, trackH / 2f, trackH / 2f, progressPaint);
                canvas.drawCircle(fillX, trackY, Dim.dp6, thumbPaint);
            }

            // Time labels
            canvas.drawText(formatTime(positionMs), padX, h - Dim.dp2, labelPaint);
            String endText = formatTime(durationMs);
            float endW = labelPaint.measureText(endText);
            canvas.drawText(endText, w - padX - endW, h - Dim.dp2, labelPaint);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (durationMs <= 0) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                    || action == MotionEvent.ACTION_UP) {
                float padX = Dim.dp8;
                float usableW = Math.max(1f, getWidth() - padX * 2f);
                float frac = Math.max(0f, Math.min(1f, (event.getX() - padX) / usableW));
                long targetMs = (long) (frac * durationMs);
                positionMs = targetMs;
                invalidate();
                if (action == MotionEvent.ACTION_UP) {
                    onSeekListener.onSeek(targetMs);
                }
                return true;
            }
            return super.onTouchEvent(event);
        }
    }
}
