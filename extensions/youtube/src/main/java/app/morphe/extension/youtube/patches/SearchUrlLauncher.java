/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.queue.PlaylistQueueRenderer.NavigationEndpoint;
import app.morphe.extension.shared.innertube.queue.PlaylistQueueRenderer.WatchEndpoint;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.patches.playback.AccountSwitchPlaybackKeeper;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.VideoState;

/**
 * Allows pasting any YouTube video URL (including timestamps like {@code t=1m30s}, {@code t=90},
 * {@code start=45}, or {@code #t=2:15}) directly into the YouTube search bar and immediately
 * playing the video at that exact timestamp.
 *
 * <p>Never replaces YouTube's own {@code OnEditorActionListener}, so normal text searches remain
 * completely untouched.</p>
 */
public final class SearchUrlLauncher {

    public static final class ParsedLink {
        public final String videoId;
        public final long startTimeSeconds;
        @Nullable
        public final String playlistId;
        public final boolean isShort;

        public ParsedLink(String videoId, long startTimeSeconds,
                          @Nullable String playlistId, boolean isShort) {
            this.videoId = videoId;
            this.startTimeSeconds = Math.max(0L, startTimeSeconds);
            this.playlistId = playlistId;
            this.isShort = isShort;
        }

        public String launchKey() {
            return videoId + "@" + startTimeSeconds + (isShort ? "#s" : "");
        }

        public String canonicalUrl() {
            StringBuilder sb = new StringBuilder("https://www.youtube.com/");
            if (isShort) {
                sb.append("shorts/").append(videoId);
                if (startTimeSeconds > 0L) {
                    sb.append("?t=").append(startTimeSeconds);
                }
            } else {
                sb.append("watch?v=").append(videoId);
                if (playlistId != null && !playlistId.isEmpty()) {
                    sb.append("&list=").append(playlistId);
                }
                if (startTimeSeconds > 0L) {
                    sb.append("&t=").append(startTimeSeconds).append('s');
                }
            }
            return sb.toString();
        }
    }

    private static final String ACTION_BAR_TAG = "morphe_search_url_action_bar";
    private static final long DETECTED_LINK_FRESH_MS = 10_000L;
    private static final long DUPLICATE_LAUNCH_GUARD_MS = 2_500L;

    // Matches URLs with or without http(s):// scheme inside pasted text.
    private static final Pattern YOUTUBE_URL_PATTERN = Pattern.compile(
            "(?i)(?:https?://)?(?:(?:www|m|mobile|music)\\.)?(?:youtube\\.com|youtube-nocookie\\.com|youtu\\.be)/[^\\s\"'<>]+"
    );
    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern COMPOUND_TIME_PATTERN = Pattern.compile(
            "(?i)^(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s?)?$"
    );
    private static final Pattern COLON_TIME_PATTERN = Pattern.compile("^(\\d{1,3}):(\\d{1,2})(?::(\\d{1,2}))?$");

    private static final Set<View> hookedContainers =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<EditText> hookedInputs =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<Activity, WeakReference<View>> activeActionBars =
            new WeakHashMap<>();

    private static volatile int cachedSearchEditTextId = Integer.MIN_VALUE;
    @Nullable
    private static volatile ParsedLink lastDetectedLink;
    private static volatile long lastDetectedAtMs;
    @Nullable
    private static volatile WeakReference<EditText> activeSearchEditTextRef;
    @Nullable
    private static volatile String lastLaunchedKey;
    private static volatile long lastLaunchedAtMs;

    private SearchUrlLauncher() {
    }

    /**
     * Pure-Java parser (safe to unit-test without Android framework) that extracts a YouTube
     * video ID, optional playlist ID, Shorts flag, and start timestamp in seconds from pasted
     * text or a direct URL.
     */
    @Nullable
    public static ParsedLink parseYouTubeUrl(@Nullable String rawInput) {
        if (rawInput == null) {
            return null;
        }
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        Matcher urlMatcher = YOUTUBE_URL_PATTERN.matcher(trimmed);
        if (!urlMatcher.find()) {
            return null;
        }

        String matched = stripTrailingPunctuation(urlMatcher.group());
        String withoutScheme = matched.replaceFirst("(?i)^https?://", "");
        int firstSlash = withoutScheme.indexOf('/');
        if (firstSlash <= 0 || firstSlash >= withoutScheme.length() - 1) {
            return null;
        }

        String host = withoutScheme.substring(0, firstSlash).toLowerCase(Locale.ROOT);
        String remainder = withoutScheme.substring(firstSlash);

        String fragment = null;
        int hashIdx = remainder.indexOf('#');
        if (hashIdx >= 0) {
            fragment = remainder.substring(hashIdx + 1);
            remainder = remainder.substring(0, hashIdx);
        }

        String query = null;
        int queryIdx = remainder.indexOf('?');
        if (queryIdx >= 0) {
            query = remainder.substring(queryIdx + 1);
            remainder = remainder.substring(0, queryIdx);
        }

        Map<String, String> params = parseQueryParams(query);
        String videoId = null;
        boolean isShort = false;

        if (host.equals("youtu.be") || host.endsWith(".youtu.be")) {
            String[] segments = splitPathSegments(remainder);
            if (segments.length >= 1) {
                videoId = segments[0];
            }
        } else if (host.equals("youtube.com")
                || host.endsWith(".youtube.com")
                || host.equals("youtube-nocookie.com")
                || host.endsWith(".youtube-nocookie.com")) {
            String[] segments = splitPathSegments(remainder);
            if (segments.length >= 1) {
                String first = segments[0].toLowerCase(Locale.ROOT);
                switch (first) {
                    case "watch":
                        videoId = params.get("v");
                        break;
                    case "shorts":
                        if (segments.length >= 2) {
                            videoId = segments[1];
                            isShort = true;
                        }
                        break;
                    case "live":
                    case "embed":
                    case "v":
                        if (segments.length >= 2) {
                            videoId = segments[1];
                        }
                        break;
                    default:
                        if (params.containsKey("v")) {
                            videoId = params.get("v");
                        }
                        break;
                }
            }
        }

        if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) {
            return null;
        }

        long startSeconds = extractStartTimeSeconds(params, fragment);
        String playlistId = params.get("list");
        if (playlistId != null && playlistId.isEmpty()) {
            playlistId = null;
        }

        return new ParsedLink(videoId, startSeconds, playlistId, isShort);
    }

    /**
     * Parses YouTube timestamp expressions into seconds:
     * {@code "90"}, {@code "90s"}, {@code "1m30s"}, {@code "1h2m3s"}, {@code "2:15"}, {@code "1:02:05"}.
     */
    public static long parseTimestampSeconds(@Nullable String raw) {
        if (raw == null) {
            return 0L;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return 0L;
        }
        // Strip leading "t=" if passed directly from a fragment.
        if (value.regionMatches(true, 0, "t=", 0, 2)) {
            value = value.substring(2).trim();
        }
        if (value.isEmpty()) {
            return 0L;
        }

        // Plain integer seconds (or fractional like "90.5")
        if (value.matches("^\\d+(?:\\.\\d+)?$")) {
            try {
                return Math.max(0L, (long) Double.parseDouble(value));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }

        Matcher colon = COLON_TIME_PATTERN.matcher(value);
        if (colon.matches()) {
            try {
                long first = Long.parseLong(colon.group(1));
                long second = Long.parseLong(colon.group(2));
                String thirdGroup = colon.group(3);
                if (thirdGroup != null) {
                    long third = Long.parseLong(thirdGroup);
                    return first * 3600L + second * 60L + third;
                }
                return first * 60L + second;
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }

        Matcher compound = COMPOUND_TIME_PATTERN.matcher(value);
        if (compound.matches()) {
            String h = compound.group(1);
            String m = compound.group(2);
            String s = compound.group(3);
            if (h != null || m != null || s != null) {
                long total = 0L;
                try {
                    if (h != null) total += Long.parseLong(h) * 3600L;
                    if (m != null) total += Long.parseLong(m) * 60L;
                    if (s != null) total += Long.parseLong(s);
                    return Math.max(0L, total);
                } catch (NumberFormatException ignored) {
                    return 0L;
                }
            }
        }
        return 0L;
    }

    /**
     * Formats seconds into {@code M:SS} or {@code H:MM:SS} for the play prompt label.
     */
    public static String formatTimestamp(long totalSeconds) {
        long clamped = Math.max(0L, totalSeconds);
        long hours = clamped / 3600L;
        long minutes = (clamped % 3600L) / 60L;
        long seconds = clamped % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    /**
     * Hooked from {@code NavigationBar.setToolbar(FrameLayout)}.
     */
    public static void attachToToolbar(@Nullable FrameLayout toolbarLayout) {
        if (toolbarLayout == null) {
            return;
        }
        Utils.runOnMainThreadNowOrLater(() -> {
            try {
                scanAndHookContainer(toolbarLayout);
            } catch (Exception ex) {
                Logger.printException(() -> "SearchUrlLauncher.attachToToolbar failure", ex);
            }
        });
    }

    /**
     * Hooked from {@code NavigationBar.searchBarResultsViewLoaded(View)}.
     * Handles the case where the user pasted a YouTube URL and pressed the soft keyboard's
     * Search icon, triggering YouTube's search results screen.
     */
    public static void onSearchResultsLoaded(@Nullable View searchResultsView) {
        if (searchResultsView == null) {
            return;
        }
        Utils.runOnMainThreadNowOrLater(() -> {
            try {
                // Also scan the root view in case the search EditText was inflated alongside results.
                View root = searchResultsView.getRootView();
                if (root instanceof ViewGroup rootGroup) {
                    scanAndHookContainer(rootGroup);
                }

                ParsedLink candidate = null;
                EditText activeEdit = activeSearchEditTextRef != null ? activeSearchEditTextRef.get() : null;
                if (activeEdit != null && activeEdit.getText() != null) {
                    candidate = parseYouTubeUrl(activeEdit.getText().toString());
                }
                if (candidate == null) {
                    ParsedLink recent = lastDetectedLink;
                    if (recent != null && (SystemClock.elapsedRealtime() - lastDetectedAtMs) <= DETECTED_LINK_FRESH_MS) {
                        candidate = recent;
                    }
                }
                if (candidate != null) {
                    launchParsedLink(searchResultsView.getContext(), candidate, activeEdit);
                }
            } catch (Exception ex) {
                Logger.printException(() -> "SearchUrlLauncher.onSearchResultsLoaded failure", ex);
            }
        });
    }

    private static void scanAndHookContainer(ViewGroup container) {
        EditText editText = findSearchEditText(container);
        if (editText != null) {
            hookSearchEditText(editText);
        }

        if (!hookedContainers.add(container)) {
            return;
        }

        container.addOnLayoutChangeListener((v, left, top, right, bottom,
                                             oldLeft, oldTop, oldRight, oldBottom) -> {
            try {
                EditText found = findSearchEditText(container);
                if (found != null) {
                    hookSearchEditText(found);
                }
            } catch (Exception ignored) {
            }
        });
    }

    @Nullable
    private static EditText findSearchEditText(View root) {
        int searchId = getSearchEditTextId();
        if (searchId != 0) {
            View byId = root.findViewById(searchId);
            if (byId instanceof EditText editText) {
                return editText;
            }
        }
        if (root instanceof EditText editText) {
            return editText;
        }
        if (root instanceof ViewGroup group) {
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                EditText child = findSearchEditText(group.getChildAt(i));
                if (child != null) {
                    return child;
                }
            }
        }
        return null;
    }

    private static int getSearchEditTextId() {
        int id = cachedSearchEditTextId;
        if (id == Integer.MIN_VALUE) {
            id = ResourceUtils.getIdentifier(ResourceType.ID, "search_edit_text");
            cachedSearchEditTextId = id;
        }
        return id;
    }

    private static void hookSearchEditText(EditText editText) {
        activeSearchEditTextRef = new WeakReference<>(editText);
        if (!hookedInputs.add(editText)) {
            return;
        }

        editText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                try {
                    String text = s != null ? s.toString() : "";
                    ParsedLink parsed = parseYouTubeUrl(text);
                    Activity activity = resolveActivity(editText.getContext());
                    if (parsed != null) {
                        lastDetectedLink = parsed;
                        lastDetectedAtMs = SystemClock.elapsedRealtime();
                        activeSearchEditTextRef = new WeakReference<>(editText);
                        if (activity != null) {
                            showActionBar(activity, editText, parsed);
                        }
                    } else {
                        lastDetectedLink = null;
                        if (activity != null) {
                            dismissActionBar(activity);
                        }
                    }
                } catch (Exception ex) {
                    Logger.printException(() -> "SearchUrlLauncher text watcher failure", ex);
                }
            }
        });

        editText.setOnKeyListener((v, keyCode, event) -> {
            if (event == null) {
                return false;
            }
            if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                Editable editable = editText.getText();
                ParsedLink parsed = parseYouTubeUrl(editable != null ? editable.toString() : null);
                if (parsed != null) {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        launchParsedLink(editText.getContext(), parsed, editText);
                    }
                    return true;
                }
            }
            return false;
        });

        editText.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                Activity activity = resolveActivity(editText.getContext());
                if (activity != null) {
                    dismissActionBar(activity);
                }
            }
        });
    }

    private static void showActionBar(Activity activity, EditText anchor, ParsedLink link) {
        if (activity.isFinishing() || activity.isDestroyed() || activity.getWindow() == null) {
            return;
        }
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof FrameLayout decorFrame)) {
            return;
        }

        dismissActionBar(activity);

        final boolean dark = Utils.isDarkModeEnabled();
        final int bgColor = dark ? 0xF21F1F1F : 0xF5FFFFFF;
        final int borderColor = dark ? 0x38FFFFFF : 0x26000000;
        final int textColor = ThemeUtils.getAppForegroundColor();
        final int accentColor = 0xFFFF0033;

        LinearLayout bar = new LinearLayout(activity);
        bar.setTag(ACTION_BAR_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClickable(true);
        bar.setFocusable(true);
        bar.setPadding(Dim.dp(14), Dim.dp(10), Dim.dp(14), Dim.dp(10));
        bar.setElevation(Dim.dp(8));

        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(Dim.dp(14));
        background.setColor(bgColor);
        background.setStroke(Math.max(1, Dim.dp(1)), borderColor);
        bar.setBackground(background);

        TextView playIcon = new TextView(activity);
        playIcon.setText("\u25B6");
        playIcon.setTextColor(accentColor);
        playIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        playIcon.setPadding(0, 0, Dim.dp(10), 0);
        bar.addView(playIcon);

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        );
        textCol.setLayoutParams(colLp);

        TextView titleView = new TextView(activity);
        titleView.setText(link.startTimeSeconds > 0L
                ? "Play link at " + formatTimestamp(link.startTimeSeconds)
                : (link.isShort ? "Play Short link" : "Play YouTube link"));
        titleView.setTextColor(textColor);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setTypeface(null, Typeface.BOLD);
        textCol.addView(titleView);

        TextView subView = new TextView(activity);
        subView.setText("Video " + link.videoId + " \u00B7 Tap to open directly");
        subView.setTextColor(dark ? 0xB3FFFFFF : 0x99000000);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        textCol.addView(subView);

        bar.addView(textCol);

        bar.setOnClickListener(v -> launchParsedLink(activity, link, anchor));

        int[] anchorLoc = new int[2];
        anchor.getLocationInWindow(anchorLoc);
        int topMargin = anchorLoc[1] + anchor.getHeight() + Dim.dp(8);
        if (topMargin < Dim.dp(56)) {
            topMargin = Dim.dp(84);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
        );
        lp.topMargin = topMargin;
        lp.leftMargin = Dim.dp(12);
        lp.rightMargin = Dim.dp(12);
        bar.setLayoutParams(lp);

        bar.setAlpha(0f);
        decorFrame.addView(bar);
        bar.animate().alpha(1f).setDuration(130L).start();
        activeActionBars.put(activity, new WeakReference<>(bar));
    }

    private static void dismissActionBar(Activity activity) {
        WeakReference<View> ref = activeActionBars.remove(activity);
        View existing = ref != null ? ref.get() : null;
        if (existing != null && existing.getParent() instanceof ViewGroup parent) {
            parent.removeView(existing);
        }
        if (activity.getWindow() != null && activity.getWindow().getDecorView() instanceof ViewGroup decor) {
            View tagged = decor.findViewWithTag(ACTION_BAR_TAG);
            if (tagged != null && tagged.getParent() instanceof ViewGroup parent) {
                parent.removeView(tagged);
            }
        }
    }

    private static void launchParsedLink(Context context, ParsedLink link, @Nullable EditText sourceInput) {
        long now = SystemClock.elapsedRealtime();
        String key = link.launchKey();
        if (key.equals(lastLaunchedKey) && (now - lastLaunchedAtMs) < DUPLICATE_LAUNCH_GUARD_MS) {
            return;
        }
        lastLaunchedKey = key;
        lastLaunchedAtMs = now;
        lastDetectedLink = null;

        Activity activity = resolveActivity(context);
        if (activity != null) {
            dismissActionBar(activity);
        }
        if (sourceInput != null) {
            hideKeyboard(sourceInput);
            sourceInput.setText("");
        }

        final long startTimeMs = link.startTimeSeconds * 1000L;
        Logger.printDebug(() -> "SearchUrlLauncher launching video=" + link.videoId
                + " startMs=" + startTimeMs + " isShort=" + link.isShort);

        // If the exact video is already loaded, seek directly right away AND route to bring player forward.
        boolean alreadyLoaded = link.videoId.equals(VideoInformation.getVideoId())
                && PlayerType.getCurrent() != null
                && !PlayerType.getCurrent().isNoneOrHidden();

        if (!link.isShort) {
            try {
                WatchEndpoint.Builder watch = WatchEndpoint.newBuilder()
                        .setVideoId(link.videoId);
                if (link.playlistId != null && !link.playlistId.isEmpty()) {
                    watch.setPlaylistId(link.playlistId);
                }
                if (link.startTimeSeconds > 0L) {
                    watch.setStartTimeSeconds((float) link.startTimeSeconds);
                }

                byte[] command = NavigationEndpoint.newBuilder()
                        .setWatchEndpoint(watch)
                        .build()
                        .toByteArray();

                Map<String, Object> routeContext = new HashMap<>();
                routeContext.put(
                        AccountSwitchPlaybackKeeper.HANDOFF_CONTEXT,
                        new AccountSwitchPlaybackKeeper.HandoffRequest(
                                link.videoId,
                                startTimeMs,
                                true,
                                null
                        )
                );

                boolean executed = CommandRouterPatch.executeCommand(command, routeContext);
                if (executed) {
                    if (alreadyLoaded && startTimeMs > 0L) {
                        VideoInformation.seekTo(startTimeMs);
                    }
                    if (startTimeMs > 0L) {
                        scheduleSeekVerification(link.videoId, startTimeMs, 0, 0);
                    }
                    return;
                }
            } catch (Exception ex) {
                Logger.printException(() -> "SearchUrlLauncher CommandRouter dispatch failed, falling back to Intent", ex);
            }
        }

        // Fallback for Shorts links or if CommandRouter was unavailable.
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link.canonicalUrl()));
            intent.setPackage(context.getPackageName());
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            if (!link.isShort && startTimeMs > 0L) {
                scheduleSeekVerification(link.videoId, startTimeMs, 0, 0);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "SearchUrlLauncher Intent fallback failure", ex);
        }
    }

    private static void scheduleSeekVerification(String videoId, long targetPositionMs,
                                                 int pollCount, int seekAttempts) {
        if (targetPositionMs <= 0L || pollCount > 18 || seekAttempts >= 2) {
            return;
        }
        Utils.runOnMainThreadDelayed(() -> {
            try {
                if (!videoId.equals(VideoInformation.getVideoId())) {
                    scheduleSeekVerification(videoId, targetPositionMs, pollCount + 1, seekAttempts);
                    return;
                }
                long duration = VideoInformation.getVideoLength();
                VideoState state = VideoState.getCurrent();
                if (duration <= 0L || (state != VideoState.PLAYING && state != VideoState.PAUSED)) {
                    scheduleSeekVerification(videoId, targetPositionMs, pollCount + 1, seekAttempts);
                    return;
                }
                long clampedTarget = Math.min(targetPositionMs, Math.max(0L, duration - 1000L));
                long currentTime = VideoInformation.getVideoTime();
                if (Math.abs(currentTime - clampedTarget) <= 2_500L) {
                    return;
                }
                Logger.printDebug(() -> "SearchUrlLauncher verifying timestamp seek to " + clampedTarget
                        + "ms (current=" + currentTime + "ms)");
                VideoInformation.seekTo(clampedTarget);
                scheduleSeekVerification(videoId, clampedTarget, pollCount + 2, seekAttempts + 1);
            } catch (Exception ex) {
                Logger.printException(() -> "SearchUrlLauncher seek verification failure", ex);
            }
        }, 350L);
    }

    private static void hideKeyboard(View view) {
        try {
            InputMethodManager imm = (InputMethodManager) view.getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    @Nullable
    private static Activity resolveActivity(@Nullable Context context) {
        Context current = context;
        while (current instanceof ContextWrapper wrapper) {
            if (current instanceof Activity activity) {
                return activity;
            }
            current = wrapper.getBaseContext();
        }
        return null;
    }

    private static String stripTrailingPunctuation(String raw) {
        int end = raw.length();
        while (end > 0) {
            char c = raw.charAt(end - 1);
            if (c == '.' || c == ',' || c == ')' || c == ']' || c == ';' || c == '!' || c == '?') {
                end--;
            } else {
                break;
            }
        }
        return raw.substring(0, end);
    }

    private static String[] splitPathSegments(String path) {
        String clean = path;
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.isEmpty()) {
            return new String[0];
        }
        return clean.split("/");
    }

    private static Map<String, String> parseQueryParams(@Nullable String query) {
        Map<String, String> result = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return result;
        }
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                key = URLDecoder.decode(key, StandardCharsets.UTF_8.name());
                value = URLDecoder.decode(value, StandardCharsets.UTF_8.name());
            } catch (Exception ignored) {
            }
            result.put(key.toLowerCase(Locale.ROOT), value);
        }
        return result;
    }

    private static long extractStartTimeSeconds(Map<String, String> params, @Nullable String fragment) {
        long seconds = parseTimestampSeconds(params.get("t"));
        if (seconds > 0L) return seconds;
        seconds = parseTimestampSeconds(params.get("start"));
        if (seconds > 0L) return seconds;
        seconds = parseTimestampSeconds(params.get("time_continue"));
        if (seconds > 0L) return seconds;
        if (fragment != null && !fragment.isEmpty()) {
            Map<String, String> fragParams = parseQueryParams(fragment);
            seconds = parseTimestampSeconds(fragParams.get("t"));
            if (seconds > 0L) return seconds;
            seconds = parseTimestampSeconds(fragment);
            if (seconds > 0L) return seconds;
        }
        return 0L;
    }
}
