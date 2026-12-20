/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.patches.utils.requests.ReactionVideosRequest;
import app.morphe.extension.youtube.patches.utils.requests.ReactionVideosRequest.ReactionVideo;
import app.morphe.extension.youtube.shared.PipDismissHelper;

/**
 * Displays creator reaction videos matched to the currently playing video below the player.
 */
public final class ReactionVideosSheet {

    private static final int DIALOG_ANIM_MS = 260;

    private ReactionVideosSheet() {
    }

    public static void showForCurrentVideo(@Nullable Activity caller) {
        Activity activity = caller != null ? caller : Utils.getActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        final String videoId = VideoInformation.getVideoId();
        final String title = VideoInformation.getVideoTitle();
        final String channel = VideoInformation.getChannelName();
        if (!VideoInformation.isVideoId(videoId) || title.isEmpty()) {
            Utils.showSnackbarShort(str("morphe_reaction_videos_empty"));
            return;
        }

        SheetBottomDialog.DraggableLinearLayout root = SheetBottomDialog.createMainLayout(activity, null);
        root.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp12);

        View pill = new View(activity);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(Dim.dp(3));
        pillBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 64));
        pill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        pillLp.bottomMargin = Dim.dp8;
        root.addView(pill, pillLp);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView heading = new TextView(activity);
        heading.setText(str("morphe_reaction_videos_title"));
        heading.setTextSize(17);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setTextColor(ThemeUtils.getDialogTitleColor());
        titleCol.addView(heading);

        TextView sub = new TextView(activity);
        sub.setText(title);
        sub.setTextSize(12);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 180));
        titleCol.addView(sub);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(activity);
        closeBtn.setText("✕");
        closeBtn.setTextSize(14);
        closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        closeBtn.setTextColor(ThemeUtils.getCancelOrNeutralButtonTextColor());
        closeBtn.setBackground(CustomDialog.createRoundedBackground(16,
                ThemeUtils.getCancelOrNeutralButtonBackgroundColor()));
        closeBtn.setPadding(Dim.dp12, Dim.dp6, Dim.dp12, Dim.dp6);
        header.addView(closeBtn);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = Dim.dp8;
        root.addView(header, headerLp);

        FrameLayout bodyFrame = new FrameLayout(activity);
        ListView listView = new ListView(activity);
        listView.setDivider(null);
        listView.setDividerHeight(Dim.dp(6));
        ProgressBar loader = new ProgressBar(activity);
        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(Dim.dp36, Dim.dp36, Gravity.CENTER);
        TextView empty = new TextView(activity);
        empty.setText(str("morphe_reaction_videos_empty"));
        empty.setTextSize(14);
        empty.setGravity(Gravity.CENTER);
        empty.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 180));
        empty.setVisibility(View.GONE);

        bodyFrame.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bodyFrame.addView(loader, progLp);
        bodyFrame.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(bodyFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(52)));

        SheetBottomDialog.SlideDialog dialog = SheetBottomDialog.createSlideDialog(activity, root, DIALOG_ANIM_MS);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        PipDismissHelper.dismissOnPip(dialog);

        final List<ReactionVideo>[] data = new List[]{Collections.emptyList()};
        final LruCache<String, Bitmap> thumbCache = new LruCache<>(60);
        final Set<String> inFlight = Collections.synchronizedSet(new HashSet<>());

        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return data[0].size(); }
            @Override public Object getItem(int pos) { return data[0].get(pos); }
            @Override public long getItemId(int pos) { return pos; }

            @Override
            public View getView(int pos, View convertView, ViewGroup parent) {
                RowHolder h;
                if (convertView == null) {
                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Dim.dp4, Dim.dp4, Dim.dp4, Dim.dp4);

                    FrameLayout tb = new FrameLayout(activity);
                    ImageView iv = new ImageView(activity);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(withAlpha(ThemeUtils.getDialogTextColor(), 24));
                    iv.setClipToOutline(true);
                    iv.setOutlineProvider(new ViewOutlineProvider() {
                        @Override public void getOutline(View v, Outline o) {
                            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Dim.dp8);
                        }
                    });
                    tb.addView(iv, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    TextView dur = new TextView(activity);
                    dur.setTextSize(10);
                    dur.setTypeface(Typeface.DEFAULT_BOLD);
                    dur.setTextColor(Color.WHITE);
                    dur.setPadding(Dim.dp4, Dim.dp1, Dim.dp4, Dim.dp1);
                    dur.setBackground(CustomDialog.createRoundedBackground(4, 0xCC000000));
                    FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM | Gravity.END);
                    dlp.rightMargin = Dim.dp4;
                    dlp.bottomMargin = Dim.dp4;
                    tb.addView(dur, dlp);

                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(Dim.dp(124), Dim.dp(70));
                    tlp.rightMargin = Dim.dp10;
                    row.addView(tb, tlp);

                    LinearLayout meta = new LinearLayout(activity);
                    meta.setOrientation(LinearLayout.VERTICAL);
                    TextView tv = new TextView(activity);
                    tv.setTextSize(14);
                    tv.setMaxLines(2);
                    tv.setEllipsize(TextUtils.TruncateAt.END);
                    tv.setTextColor(ThemeUtils.getDialogTitleColor());
                    meta.addView(tv);

                    TextView ch = new TextView(activity);
                    ch.setTextSize(12);
                    ch.setSingleLine(true);
                    ch.setEllipsize(TextUtils.TruncateAt.END);
                    ch.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 190));
                    meta.addView(ch);

                    TextView info = new TextView(activity);
                    info.setTextSize(11);
                    info.setSingleLine(true);
                    info.setTextColor(ThemeUtils.getOkButtonBackgroundColor());
                    meta.addView(info);

                    row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    h = new RowHolder(iv, dur, tv, ch, info);
                    row.setTag(h);
                    convertView = row;
                } else {
                    h = (RowHolder) convertView.getTag();
                }

                ReactionVideo item = data[0].get(pos);
                h.title.setText(item.title);
                h.channel.setText(item.channelName);
                h.info.setText(item.metadataText);
                if (item.lengthText.isEmpty()) {
                    h.dur.setVisibility(View.GONE);
                } else {
                    h.dur.setVisibility(View.VISIBLE);
                    h.dur.setText(item.lengthText);
                }
                bindThumb(h.thumb, item.thumbnailUrl, thumbCache, inFlight, dialog);
                return convertView;
            }
        };

        listView.setAdapter(adapter);
        listView.setOnItemClickListener((p, v, pos, id) -> {
            if (pos < 0 || pos >= data[0].size()) return;
            ReactionVideo picked = data[0].get(pos);
            dialog.dismiss();
            Utils.runOnMainThreadDelayed(() ->
                    LoadVideoPatch.openUrl("https://www.youtube.com/watch?v=" + picked.videoId, false), DIALOG_ANIM_MS);
        });
        listView.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos < 0 || pos >= data[0].size()) return false;
            ReactionVideo picked = data[0].get(pos);
            LandscapeRelatedMenuHelper.showCardMenu(activity, picked.videoId, picked.title);
            return true;
        });

        dialog.show();
        Utils.runOnBackgroundThread(() -> {
            List<ReactionVideo> fetched = ReactionVideosRequest.fetchReactions(videoId, title, channel);
            Utils.runOnMainThread(() -> {
                if (!dialog.isShowing()) return;
                loader.setVisibility(View.GONE);
                data[0] = fetched;
                adapter.notifyDataSetChanged();
                empty.setVisibility(fetched.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private static void bindThumb(ImageView iv, String url, LruCache<String, Bitmap> cache,
                                  Set<String> inFlight, SheetBottomDialog.SlideDialog dialog) {
        iv.setTag(url);
        Bitmap cached = cache.get(url);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        if (!inFlight.add(url)) return;
        Utils.runOnBackgroundThread(() -> {
            Bitmap bmp = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                if (conn.getResponseCode() == 200) {
                    try (InputStream is = conn.getInputStream()) {
                        bmp = BitmapFactory.decodeStream(is);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
                inFlight.remove(url);
            }
            if (bmp != null) {
                cache.put(url, bmp);
                Bitmap finalBmp = bmp;
                Utils.runOnMainThread(() -> {
                    if (dialog.isShowing() && url.equals(iv.getTag())) {
                        iv.setImageBitmap(finalBmp);
                    }
                });
            }
        });
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static final class RowHolder {
        final ImageView thumb;
        final TextView dur;
        final TextView title;
        final TextView channel;
        final TextView info;

        RowHolder(ImageView thumb, TextView dur, TextView title, TextView channel, TextView info) {
            this.thumb = thumb;
            this.dur = dur;
            this.title = title;
            this.channel = channel;
            this.info = info;
        }
    }
}
