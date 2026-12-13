/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.notifications;

import static app.morphe.extension.shared.StringRef.str;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.SheetBottomDialog;
import app.morphe.extension.youtube.patches.notifications.CommentRepliesInbox.Entry;

/**
 * In-app sheet displaying captured comment replies &amp; mentions (even with OS push
 * notifications disabled) alongside a direct built-in viewer for the user's posted comments.
 */
public final class CommentRepliesSheet {

    private static final String GOOGLE_YT_COMMENTS_URL =
            "https://myactivity.google.com/page?page=youtube_comments";
    private static final int DIALOG_ANIM_MS = 260;

    private final Context context;
    private final Dialog dialog;
    private final List<Entry> entries;
    private final EntriesAdapter adapter;
    private final TextView emptyView;
    private final TextView subtitleView;

    public static void show(@Nullable Context context) {
        android.app.Activity liveActivity =
                app.morphe.extension.youtube.downloads.DownloadManagerSheet.findLiveActivity(context);
        if (liveActivity == null) {
            return;
        }
        try {
            new CommentRepliesSheet(liveActivity).dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "CommentRepliesSheet show failure", ex);
        }
    }

    private CommentRepliesSheet(@NonNull Context context) {
        this.context = context;
        this.entries = CommentRepliesInbox.getEntries();

        SheetBottomDialog.DraggableLinearLayout mainLayout =
                SheetBottomDialog.createMainLayout(context, null);
        mainLayout.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp12);

        // Handle pill
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(Dim.dp(3));
        handleBg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 64));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Dim.dp(36), Dim.dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = Dim.dp8;
        mainLayout.addView(handle, handleLp);

        // Header
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(context);
        titleView.setText(str("morphe_comment_replies_sheet_title"));
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(ThemeUtils.getDialogTitleColor());
        titleCol.addView(titleView);

        subtitleView = new TextView(context);
        subtitleView.setText(str("morphe_comment_replies_captured_count", String.valueOf(entries.size())));
        subtitleView.setTextSize(12);
        subtitleView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 185));
        titleCol.addView(subtitleView);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = createPill(str("morphe_settings_clear"), false);
        clearBtn.setOnClickListener(v -> confirmClear());
        headerRow.addView(clearBtn, marginRight(Dim.dp(6)));

        Dialog[] dialogHolder = new Dialog[1];
        TextView closeBtn = createPill("\u2715", false);
        closeBtn.setOnClickListener(v -> {
            if (dialogHolder[0] != null) dialogHolder[0].dismiss();
        });
        headerRow.addView(closeBtn);
        mainLayout.addView(headerRow);

        // Action row: open My Posted Comments inside-app viewer + Notification mentions
        LinearLayout actionsRow = new LinearLayout(context);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = Dim.dp10;
        actionsLp.bottomMargin = Dim.dp10;

        TextView myCommentsBtn = createPill(str("morphe_comment_replies_my_comments_button"), true);
        myCommentsBtn.setGravity(Gravity.CENTER);
        myCommentsBtn.setOnClickListener(v -> showMyCommentsWebDialog(context));
        LinearLayout.LayoutParams myLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actionsRow.addView(myCommentsBtn, myLp);
        mainLayout.addView(actionsRow, actionsLp);

        // List container
        FrameLayout listFrame = new FrameLayout(context);
        ListView listView = new ListView(context);
        listView.setDivider(null);
        listView.setDividerHeight(Dim.dp(6));
        adapter = new EntriesAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < entries.size()) {
                Entry entry = entries.get(pos);
                if (dialogHolder[0] != null) {
                    dialogHolder[0].dismiss();
                }
                CommentRepliesInbox.openCommentThread(context, entry.videoId, entry.commentId);
            }
        });
        listFrame.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(context);
        emptyView.setText(str("morphe_comment_replies_empty"));
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setTextSize(13);
        emptyView.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 190));
        emptyView.setPadding(Dim.dp16, Dim.dp16, Dim.dp16, Dim.dp16);
        listFrame.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mainLayout.addView(listFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Dim.pctHeight(48)));

        updateEmptyState();

        dialog = SheetBottomDialog.createSlideDialog(context, mainLayout, DIALOG_ANIM_MS);
        dialogHolder[0] = dialog;
    }

    private void confirmClear() {
        if (entries.isEmpty()) {
            return;
        }
        new CustomDialog.Builder(context)
                .setTitle(str("morphe_settings_clear"))
                .setMessage(str("morphe_comment_replies_clear_confirm"))
                .setOkButton(str("morphe_settings_clear"), () -> {
                    CommentRepliesInbox.clear();
                    entries.clear();
                    adapter.notifyDataSetChanged();
                    subtitleView.setText(str("morphe_comment_replies_captured_count", "0"));
                    updateEmptyState();
                })
                .setCancelButton()
                .show();
    }

    private void updateEmptyState() {
        emptyView.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
    }

    @SuppressLint("SetJavaScriptEnabled")
    public static void showMyCommentsWebDialog(@NonNull Context callerContext) {
        final android.app.Activity context =
                app.morphe.extension.youtube.downloads.DownloadManagerSheet.findLiveActivity(callerContext);
        if (context == null) {
            return;
        }
        try {
            Dialog webDialog = new Dialog(context);
            webDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(ThemeUtils.getDialogBackgroundColor());

            // Top bar
            LinearLayout topBar = new LinearLayout(context);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp8);

            TextView headerTitle = new TextView(context);
            headerTitle.setText(str("morphe_comment_replies_my_comments_button"));
            headerTitle.setTextSize(15);
            headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
            headerTitle.setTextColor(ThemeUtils.getDialogTitleColor());
            headerTitle.setMaxLines(1);
            headerTitle.setEllipsize(TextUtils.TruncateAt.END);
            topBar.addView(headerTitle, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            WebView webView = new WebView(context);

            TextView backBtn = createStaticPill("\u2190");
            backBtn.setOnClickListener(v -> {
                if (webView.canGoBack()) {
                    webView.goBack();
                } else {
                    webDialog.dismiss();
                }
            });
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            btnLp.rightMargin = Dim.dp(6);
            topBar.addView(backBtn, btnLp);

            TextView closeBtn = createStaticPill("\u2715");
            closeBtn.setOnClickListener(v -> webDialog.dismiss());
            topBar.addView(closeBtn);

            root.addView(topBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

            WebSettings ws = webView.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);

            webView.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri uri = request == null ? null : request.getUrl();
                    if (uri == null) {
                        return false;
                    }
                    String url = uri.toString();
                    String host = uri.getHost();
                    if (url.startsWith("vnd.youtube:")
                            || (host != null && (host.contains("youtube.com") || host.equals("youtu.be"))
                            && (url.contains("watch?v=") || host.equals("youtu.be") || url.contains("lc=")))) {
                        try {
                            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                            intent.setPackage(context.getPackageName());
                            if (!(context instanceof Activity)) {
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            }
                            context.startActivity(intent);
                            webDialog.dismiss();
                            return true;
                        } catch (Exception ex) {
                            Logger.printException(() -> "Deep link launch failed", ex);
                        }
                    }
                    return false;
                }
            });

            webView.loadUrl(GOOGLE_YT_COMMENTS_URL);
            root.addView(webView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            webDialog.setContentView(root, new ViewGroup.LayoutParams(
                    Dim.pctWidth(94), Dim.pctHeight(84)));
            Window window = webDialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(ThemeUtils.getDialogBackgroundColor()));
            }
            webDialog.setOnDismissListener(d -> {
                try {
                    webView.stopLoading();
                    webView.setWebViewClient(new WebViewClient());
                    if (webView.getParent() instanceof ViewGroup parent) {
                        parent.removeView(webView);
                    }
                    webView.destroy();
                } catch (Exception ignored) {
                }
            });
            webDialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "showMyCommentsWebDialog failure", ex);
            try {
                Intent fallback = new Intent(Intent.ACTION_VIEW, Uri.parse(GOOGLE_YT_COMMENTS_URL));
                if (!(context instanceof Activity)) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                context.startActivity(fallback);
            } catch (Exception fallbackEx) {
                Logger.printException(() -> "Fallback browser launch failed", fallbackEx);
            }
        }
    }

    private TextView createPill(String text, boolean selected) {
        TextView chip = new TextView(context);
        chip.setText(text);
        chip.setTextSize(13);
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setPadding(Dim.dp12, Dim.dp8, Dim.dp12, Dim.dp8);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dim.dp(18));
        if (selected) {
            bg.setColor(ThemeUtils.getOkButtonBackgroundColor());
            chip.setTextColor(ThemeUtils.getOkButtonTextColor());
        } else {
            bg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 26));
            chip.setTextColor(ThemeUtils.getDialogTextColor());
        }
        chip.setBackground(bg);
        return chip;
    }

    private static TextView createStaticPill(String text) {
        Context ctx = Utils.getContext();
        TextView chip = new TextView(ctx);
        chip.setText(text);
        chip.setTextSize(13);
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setPadding(Dim.dp12, Dim.dp6, Dim.dp12, Dim.dp6);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dim.dp(16));
        bg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 28));
        chip.setTextColor(ThemeUtils.getDialogTextColor());
        chip.setBackground(bg);
        return chip;
    }

    private static LinearLayout.LayoutParams marginRight(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = px;
        return lp;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private final class EntriesAdapter extends BaseAdapter {
        private final SimpleDateFormat fmt = new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());

        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public Object getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout card;
            TextView title;
            TextView body;
            TextView meta;
            if (convertView instanceof LinearLayout existing) {
                card = existing;
                title = (TextView) card.getChildAt(0);
                body = (TextView) card.getChildAt(1);
                meta = (TextView) card.getChildAt(2);
            } else {
                card = new LinearLayout(context);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(Dim.dp12, Dim.dp10, Dim.dp12, Dim.dp10);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(Dim.dp(10));
                bg.setColor(withAlpha(ThemeUtils.getDialogTextColor(), 18));
                card.setBackground(bg);

                title = new TextView(context);
                title.setTextSize(13);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setTextColor(ThemeUtils.getDialogTitleColor());
                title.setMaxLines(2);
                title.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(title);

                body = new TextView(context);
                body.setTextSize(13);
                body.setTextColor(ThemeUtils.getDialogTextColor());
                body.setMaxLines(3);
                body.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(body);

                meta = new TextView(context);
                meta.setTextSize(11);
                meta.setTextColor(withAlpha(ThemeUtils.getDialogTextColor(), 170));
                card.addView(meta);
            }

            Entry entry = entries.get(position);
            title.setText(entry.title.isEmpty() ? entry.videoId : entry.title);
            body.setText(entry.snippet);
            body.setVisibility(entry.snippet.isEmpty() || entry.snippet.equals(entry.title)
                    ? View.GONE : View.VISIBLE);

            String time = entry.timestampMs > 0 ? fmt.format(new Date(entry.timestampMs)) : "";
            String suffix = entry.commentId.isEmpty() ? entry.videoId : ("lc:" + entry.commentId);
            meta.setText(time.isEmpty() ? suffix : (time + "  \u2022  " + suffix));
            return card;
        }
    }
}
