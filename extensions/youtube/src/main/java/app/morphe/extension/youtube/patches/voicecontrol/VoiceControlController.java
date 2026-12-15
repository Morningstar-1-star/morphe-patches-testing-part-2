/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.voicecontrol;

import static app.morphe.extension.shared.StringRef.str;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.support.v7.widget.RecyclerView;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.shared.sponsorblock.SegmentPlaybackController;
import app.morphe.extension.shared.sponsorblock.objects.SponsorSegment;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.youtube.patches.LoadVideoPatch;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.patches.playlisttags.PlaylistTagsExplorerSheet;
import app.morphe.extension.youtube.patches.utils.requests.SaveToWatchLaterRequest;
import app.morphe.extension.youtube.patches.voicecontrol.VoiceCommandParser.ActionType;
import app.morphe.extension.youtube.patches.voicecontrol.VoiceCommandParser.ListenMode;
import app.morphe.extension.youtube.patches.voicecontrol.VoiceCommandParser.ParsedCommand;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;

/**
 * Hands-free voice command controller for YouTube playback, queue navigation,
 * scrolling, searching, and SponsorBlock skipping.
 */
@SuppressWarnings("unused")
public final class VoiceControlController {

    private static final String MIC_PILL_TAG = "morphe_voice_control_mic_pill";
    private static final int REQ_CODE_RECORD_AUDIO = 0x5643;
    private static final long RESTART_DELAY_MS = 280L;
    private static final Pattern SEARCH_VIDEO_ID_PATTERN = Pattern.compile("\"videoId\":\"([A-Za-z0-9_-]{11})\"");

    private static volatile boolean lifecycleRegistered;
    private static WeakReference<Activity> currentActivityRef = new WeakReference<>(null);
    private static WeakReference<FrameLayout> pillViewRef = new WeakReference<>(null);
    @Nullable
    private static SpeechRecognizer speechRecognizer;
    private static volatile boolean listeningActive;
    private static volatile boolean recognizerBusy;
    private static volatile int savedMediaVolume = -1;

    private VoiceControlController() {
    }

    /**
     * Injection point from {@code YouTubeActivityOnCreateFingerprint}.
     */
    public static void onMainActivityCreate(@Nullable Activity activity) {
        if (activity == null) return;
        currentActivityRef = new WeakReference<>(activity);
        registerLifecycleOnce(activity);
        Utils.runOnMainThreadDelayed(() -> syncFloatingMic(activity), 350L);
    }

    private static void registerLifecycleOnce(Activity activity) {
        if (lifecycleRegistered) return;
        Application app = activity.getApplication();
        if (app == null) return;
        lifecycleRegistered = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity a, @Nullable Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(@NonNull Activity a) {
            }

            @Override
            public void onActivityResumed(@NonNull Activity a) {
                currentActivityRef = new WeakReference<>(a);
                syncFloatingMic(a);
            }

            @Override
            public void onActivityPaused(@NonNull Activity a) {
                if (currentActivityRef.get() == a && listeningActive) {
                    stopListeningInternal(false);
                }
            }

            @Override
            public void onActivityStopped(@NonNull Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity a) {
                if (currentActivityRef.get() == a) {
                    destroyRecognizer();
                }
            }
        });
    }

    public static void syncFloatingMic(@Nullable Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) return;

        View existing = root.findViewWithTag(MIC_PILL_TAG);
        if (!Settings.VOICE_CONTROL_ENABLED.get()) {
            stopListeningInternal(false);
            if (existing != null && existing.getParent() instanceof ViewGroup p) {
                p.removeView(existing);
            }
            return;
        }

        if (existing instanceof FrameLayout pill) {
            pillViewRef = new WeakReference<>(pill);
            updatePillVisuals(pill);
            return;
        }

        FrameLayout pill = createMicPill(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Dim.dp(42), Dim.dp(42));
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.setMargins(0, 0, Dim.dp(14), Dim.dp(92));
        root.addView(pill, lp);
        pillViewRef = new WeakReference<>(pill);
        updatePillVisuals(pill);
    }

    @SuppressLint("ClickableViewAccessibility")
    private static FrameLayout createMicPill(Activity activity) {
        FrameLayout pill = new FrameLayout(activity);
        pill.setTag(MIC_PILL_TAG);
        pill.setContentDescription(str("morphe_voice_control_title"));
        pill.setElevation(Dim.dp(6));

        ImageView icon = new ImageView(activity);
        icon.setImageDrawable(new MicDrawable());
        int pad = Dim.dp(9);
        icon.setPadding(pad, pad, pad, pad);
        pill.addView(icon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final int touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        pill.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startTx, startTy;
            boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startTx = v.getTranslationX();
                        startTy = v.getTranslationY();
                        dragging = false;
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        if (!dragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                            dragging = true;
                        }
                        if (dragging) {
                            v.setTranslationX(startTx + dx);
                            v.setTranslationY(startTy + dy);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        if (!dragging) {
                            onMicPillClicked(activity);
                        }
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }
        });
        return pill;
    }

    private static void updatePillVisuals(@Nullable FrameLayout pill) {
        if (pill == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (listeningActive) {
            bg.setColor(0xE6D32F2F);
            bg.setStroke(Dim.dp(1.5f), 0xFFFFFFFF);
            pill.setAlpha(1.0f);
        } else {
            bg.setColor(0xAA181818);
            bg.setStroke(Dim.dp(1), 0x88FFFFFF);
            pill.setAlpha(0.55f);
        }
        pill.setBackground(bg);
    }

    private static void onMicPillClicked(Activity activity) {
        if (listeningActive) {
            stopListeningInternal(true);
            return;
        }
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO},
                    REQ_CODE_RECORD_AUDIO
            );
            Utils.showToastShort(str("morphe_voice_control_permission_prompt"));
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            Utils.showToastShort(str("morphe_voice_control_unavailable"));
            return;
        }
        listeningActive = true;
        updatePillVisuals(pillViewRef.get());
        ListenMode mode = getListenMode();
        if (mode == ListenMode.WAKE_WORD) {
            Utils.showToastShort(str("morphe_voice_control_listening_wake", getWakeWord()));
        } else {
            Utils.showToastShort(str("morphe_voice_control_listening_direct"));
        }
        startRecognizerTurn(activity);
    }

    private static ListenMode getListenMode() {
        try {
            return Settings.VOICE_CONTROL_MODE.get();
        } catch (Exception ignored) {
            return ListenMode.WAKE_WORD;
        }
    }

    private static String getWakeWord() {
        String word = Settings.VOICE_CONTROL_WAKE_WORD.get();
        return word == null || word.trim().isEmpty() ? "tube" : word.trim();
    }

    private static void startRecognizerTurn(@Nullable Activity activity) {
        if (!listeningActive || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        if (recognizerBusy) {
            return;
        }
        Utils.runOnMainThread(() -> {
            if (!listeningActive || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            try {
                if (speechRecognizer == null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                            && SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
                        speechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(activity);
                    } else {
                        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(activity);
                    }
                    speechRecognizer.setRecognitionListener(new RecognitionListener() {
                        @Override public void onReadyForSpeech(Bundle params) {}
                        @Override public void onBeginningOfSpeech() {}
                        @Override public void onRmsChanged(float rmsdB) {}
                        @Override public void onBufferReceived(byte[] buffer) {}
                        @Override public void onEndOfSpeech() {}

                        @Override
                        public void onError(int error) {
                            recognizerBusy = false;
                            if (!listeningActive) return;
                            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                                    || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                                stopListeningInternal(false);
                                return;
                            }
                            scheduleNextTurn();
                        }

                        @Override
                        public void onResults(Bundle results) {
                            recognizerBusy = false;
                            ArrayList<String> matches = results == null ? null
                                    : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                            handleMatches(matches);
                            if (listeningActive) {
                                if (getListenMode() == ListenMode.SINGLE) {
                                    stopListeningInternal(false);
                                } else {
                                    scheduleNextTurn();
                                }
                            }
                        }

                        @Override
                        public void onPartialResults(Bundle partialResults) {}
                        @Override
                        public void onEvent(int eventType, Bundle params) {}
                    });
                }

                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4);
                intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
                recognizerBusy = true;
                speechRecognizer.startListening(intent);
            } catch (Exception ex) {
                recognizerBusy = false;
                Logger.printException(() -> "startRecognizerTurn failure", ex);
                stopListeningInternal(false);
            }
        });
    }

    private static void scheduleNextTurn() {
        Utils.runOnMainThreadDelayed(() -> {
            if (listeningActive) {
                startRecognizerTurn(currentActivityRef.get());
            }
        }, RESTART_DELAY_MS);
    }

    private static void stopListeningInternal(boolean showToast) {
        listeningActive = false;
        recognizerBusy = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        updatePillVisuals(pillViewRef.get());
        if (showToast) {
            Utils.showToastShort(str("morphe_voice_control_stopped"));
        }
    }

    private static void destroyRecognizer() {
        stopListeningInternal(false);
        if (speechRecognizer != null) {
            try {
                speechRecognizer.destroy();
            } catch (Exception ignored) {
            }
            speechRecognizer = null;
        }
    }

    private static void handleMatches(@Nullable List<String> matches) {
        ParsedCommand cmd = VoiceCommandParser.parseBest(matches, getListenMode(), getWakeWord());
        if (cmd == null || cmd.type() == ActionType.NONE) {
            return;
        }
        executeCommand(cmd);
    }

    private static void executeCommand(ParsedCommand cmd) {
        Activity activity = currentActivityRef.get();
        if (activity == null) return;

        switch (cmd.type()) {
            case STOP_LISTENING -> stopListeningInternal(true);
            case PAUSE -> dispatchMediaKey(activity, KeyEvent.KEYCODE_MEDIA_PAUSE);
            case PLAY -> dispatchMediaKey(activity, KeyEvent.KEYCODE_MEDIA_PLAY);
            case NEXT_VIDEO -> dispatchMediaKey(activity, KeyEvent.KEYCODE_MEDIA_NEXT);
            case PREVIOUS_VIDEO -> dispatchMediaKey(activity, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            case SKIP_SPONSOR_OR_10S -> skipSponsorOrTenSeconds();
            case SEEK_RELATIVE -> VideoInformation.seekToRelative(cmd.valueMs());
            case RESTART -> VideoInformation.seekTo(0L);
            case SPEED_SET -> VideoInformation.overridePlaybackSpeed(cmd.floatValue());
            case SPEED_FASTER -> {
                float next = Math.min(4.0f, VideoInformation.getPlaybackSpeed() + 0.25f);
                VideoInformation.overridePlaybackSpeed(next);
            }
            case SPEED_SLOWER -> {
                float next = Math.max(0.25f, VideoInformation.getPlaybackSpeed() - 0.25f);
                VideoInformation.overridePlaybackSpeed(next);
            }
            case MUTE -> setMute(activity, true);
            case UNMUTE -> setMute(activity, false);
            case VOLUME_UP -> adjustVolume(activity, AudioManager.ADJUST_RAISE);
            case VOLUME_DOWN -> adjustVolume(activity, AudioManager.ADJUST_LOWER);
            case FULLSCREEN -> {
                if (PlayerType.getCurrent() != PlayerType.WATCH_WHILE_FULLSCREEN) {
                    activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F));
                    activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F));
                }
            }
            case MINIMIZE -> {
                var player = LoadVideoPatch.getPlayerInterface();
                if (player != null) {
                    player.patch_dismissPlayer();
                } else {
                    activity.onBackPressed();
                }
            }
            case NAVIGATE_BACK -> activity.onBackPressed();
            case SCROLL_DOWN -> scrollActiveList(activity, 1);
            case SCROLL_UP -> scrollActiveList(activity, -1);
            case SCROLL_TOP -> scrollActiveListToTop(activity);
            case SAVE_WATCH_LATER -> saveCurrentToWatchLater();
            case OPEN_TAGS_OR_QUEUE -> PlaylistTagsExplorerSheet.show(activity, "WL");
            case SEARCH -> openSearchQuery(activity, cmd.query());
            case PLAY_QUERY -> playSearchQuery(activity, cmd.query());
            case PLAY_VISIBLE_INDEX -> clickVisibleCard(activity, cmd.indexValue());
            case NONE -> {}
        }
    }

    private static void dispatchMediaKey(Context context, int keyCode) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        }
    }

    private static void skipSponsorOrTenSeconds() {
        long nowMs = VideoInformation.getVideoTime();
        SponsorSegment[] segs = SegmentPlaybackController.getSegments();
        if (segs != null) {
            for (SponsorSegment seg : segs) {
                if (seg != null && seg.end > nowMs && seg.start <= nowMs + 5_000L) {
                    VideoInformation.seekTo(seg.end);
                    return;
                }
            }
        }
        VideoInformation.seekToRelative(10_000L);
    }

    private static void setMute(Context context, boolean mute) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if (mute) {
            savedMediaVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        } else {
            int target = savedMediaVolume > 0 ? savedMediaVolume : am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 3;
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        }
    }

    private static void adjustVolume(Context context, int direction) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
        }
    }

    private static void scrollActiveList(Activity activity, int direction) {
        View root = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(root instanceof ViewGroup group)) return;
        RecyclerView rv = findLargestVisibleRecyclerView(group);
        if (rv != null) {
            int dy = Math.round(rv.getHeight() * 0.72f) * direction;
            rv.smoothScrollBy(0, dy);
            return;
        }
        ScrollView sv = findLargestVisibleScrollView(group);
        if (sv != null) {
            int dy = Math.round(sv.getHeight() * 0.72f) * direction;
            sv.smoothScrollBy(0, dy);
        }
    }

    private static void scrollActiveListToTop(Activity activity) {
        View root = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(root instanceof ViewGroup group)) return;
        RecyclerView rv = findLargestVisibleRecyclerView(group);
        if (rv != null) {
            rv.smoothScrollToPosition(0);
            return;
        }
        ScrollView sv = findLargestVisibleScrollView(group);
        if (sv != null) {
            sv.smoothScrollTo(0, 0);
        }
    }

    private static void clickVisibleCard(Activity activity, int index) {
        View root = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(root instanceof ViewGroup group)) return;
        RecyclerView rv = findLargestVisibleRecyclerView(group);
        if (rv == null || index < 0 || index >= rv.getChildCount()) {
            Utils.showToastShort(str("morphe_voice_control_no_match"));
            return;
        }
        View child = rv.getChildAt(index);
        if (child != null) {
            child.performClick();
        }
    }

    private static void saveCurrentToWatchLater() {
        String videoId = VideoInformation.getVideoId();
        if (videoId == null || videoId.isEmpty()) return;
        Utils.submitOnBackgroundThread(() -> {
            boolean ok = SaveToWatchLaterRequest.saveToWatchLater(
                    videoId, AuthUtils.getAuthHeaders());
            Utils.runOnMainThread(() -> Utils.showToastShort(
                    str(ok ? "morphe_landscape_saved_watch_later" : "morphe_landscape_save_failed")));
            return null;
        });
    }

    private static void openSearchQuery(Activity activity, @Nullable String query) {
        if (query == null || query.isEmpty()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.youtube.com/results?search_query="
                            + URLEncoder.encode(query, StandardCharsets.UTF_8.name())));
            intent.setPackage(activity.getPackageName());
            activity.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "openSearchQuery failure", ex);
        }
    }

    private static void playSearchQuery(Activity activity, @Nullable String query) {
        if (query == null || query.isEmpty()) return;
        Utils.submitOnBackgroundThread(() -> {
            String videoId = fetchTopSearchVideoId(query);
            Utils.runOnMainThread(() -> {
                if (videoId != null) {
                    LoadVideoPatch.openUrl("https://www.youtube.com/watch?v=" + videoId, false);
                } else {
                    openSearchQuery(activity, query);
                }
            });
            return null;
        });
    }

    @Nullable
    private static String fetchTopSearchVideoId(String query) {
        HttpURLConnection conn = null;
        try {
            String urlStr = "https://www.youtube.com/results?search_query="
                    + URLEncoder.encode(query, StandardCharsets.UTF_8.name());
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4_000);
            conn.setReadTimeout(5_000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[65536];
                int read = reader.read(buf);
                if (read > 0) {
                    Matcher m = SEARCH_VIDEO_ID_PATTERN.matcher(new String(buf, 0, read));
                    if (m.find()) {
                        return m.group(1);
                    }
                }
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "fetchTopSearchVideoId failed: " + ex.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    @Nullable
    private static RecyclerView findLargestVisibleRecyclerView(ViewGroup group) {
        RecyclerView best = null;
        int bestArea = 0;
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View c = group.getChildAt(i);
            if (!c.isShown()) continue;
            if (c instanceof RecyclerView rv && rv.getChildCount() > 0) {
                int area = rv.getWidth() * rv.getHeight();
                if (area > bestArea) {
                    best = rv;
                    bestArea = area;
                }
            }
            if (c instanceof ViewGroup sub) {
                RecyclerView candidate = findLargestVisibleRecyclerView(sub);
                if (candidate != null) {
                    int area = candidate.getWidth() * candidate.getHeight();
                    if (area > bestArea) {
                        best = candidate;
                        bestArea = area;
                    }
                }
            }
        }
        return best;
    }

    @Nullable
    private static ScrollView findLargestVisibleScrollView(ViewGroup group) {
        ScrollView best = null;
        int bestArea = 0;
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View c = group.getChildAt(i);
            if (!c.isShown()) continue;
            if (c instanceof ScrollView sv) {
                int area = sv.getWidth() * sv.getHeight();
                if (area > bestArea) {
                    best = sv;
                    bestArea = area;
                }
            }
            if (c instanceof ViewGroup sub) {
                ScrollView candidate = findLargestVisibleScrollView(sub);
                if (candidate != null) {
                    int area = candidate.getWidth() * candidate.getHeight();
                    if (area > bestArea) {
                        best = candidate;
                        bestArea = area;
                    }
                }
            }
        }
        return best;
    }

    private static final class MicDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(@NonNull Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float cx = w * 0.5f;

            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.FILL);
            float capW = w * 0.28f;
            float capTop = h * 0.14f;
            float capBot = h * 0.56f;
            canvas.drawRoundRect(cx - capW * 0.5f, capTop, cx + capW * 0.5f, capBot,
                    capW * 0.5f, capW * 0.5f, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, w * 0.08f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            float arcR = w * 0.24f;
            float arcCy = h * 0.48f;
            Path arc = new Path();
            arc.addArc(cx - arcR, arcCy - arcR * 0.6f, cx + arcR, arcCy + arcR, 0f, 180f);
            canvas.drawPath(arc, paint);

            float stemTop = arcCy + arcR;
            float stemBot = h * 0.84f;
            canvas.drawLine(cx, stemTop, cx, stemBot, paint);
            canvas.drawLine(cx - w * 0.15f, stemBot, cx + w * 0.15f, stemBot, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(@Nullable ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
