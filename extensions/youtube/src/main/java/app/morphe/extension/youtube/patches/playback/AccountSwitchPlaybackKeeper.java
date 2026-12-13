/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playback;

import android.app.Activity;
import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.HashMap;
import java.util.Map;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.queue.PlaylistQueueRenderer.NavigationEndpoint;
import app.morphe.extension.shared.innertube.queue.PlaylistQueueRenderer.WatchEndpoint;
import app.morphe.extension.youtube.patches.CommandRouterPatch;
import app.morphe.extension.youtube.patches.VideoInformation;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;
import app.morphe.extension.youtube.shared.VideoState;

/**
 * Preserves ongoing playback across YouTube account switches so changing accounts does not
 * permanently stop or close the currently playing video.
 */
public final class AccountSwitchPlaybackKeeper {

    private static final long HANDOFF_TTL_MS = 20_000L;
    private static final long RETRY_INTERVAL_MS = 220L;

    static final class SnapshotState {
        final String account;
        final String videoId;
        final String playlistId;
        final long positionMs;
        final boolean wasMinimized;
        final boolean wasPlaying;
        final long updatedElapsedMs;

        SnapshotState(String account, String videoId, String playlistId, long positionMs,
                      boolean wasMinimized, boolean wasPlaying, long updatedElapsedMs) {
            this.account = account;
            this.videoId = videoId;
            this.playlistId = playlistId;
            this.positionMs = positionMs;
            this.wasMinimized = wasMinimized;
            this.wasPlaying = wasPlaying;
            this.updatedElapsedMs = updatedElapsedMs;
        }
    }

    @Nullable
    private static volatile SnapshotState lastActivePlayback;
    @Nullable
    private static volatile SnapshotState pendingSwitchHandoff;
    @Nullable
    private static volatile SnapshotState graceDismissedPlayback;
    @Nullable
    private static volatile String lastObservedAccount;
    private static volatile long explicitlyDismissedUntilMs;
    private static volatile long softDismissedElapsedMs;

    private AccountSwitchPlaybackKeeper() {
    }

    public static boolean isEnabled() {
        return Settings.KEEP_PLAYING_ON_ACCOUNT_SWITCH.get();
    }

    /**
     * Explicit user dismissal (swipe-to-dismiss touch release or user close action).
     * Holds a brief grace copy in case YouTube fires dismissal right as an account switch occurs.
     */
    public static synchronized void onUserDismissedPlayer() {
        long now = SystemClock.elapsedRealtime();
        explicitlyDismissedUntilMs = now + 5_000L;
        if (lastActivePlayback != null && (now - lastActivePlayback.updatedElapsedMs) <= 4_000L) {
            graceDismissedPlayback = lastActivePlayback;
            softDismissedElapsedMs = now;
        }
        lastActivePlayback = null;
        pendingSwitchHandoff = null;
    }

    /**
     * Called when native account identity changes (even when PlaybackSessionPatch is inactive).
     */
    public static synchronized void onAccountIdentityObserved(@Nullable String accountKey) {
        if (!isEnabled() || accountKey == null || accountKey.isEmpty()) {
            return;
        }
        observePlayback(accountKey);
    }

    public static synchronized void handOffFromSessionSnapshot(
            String oldAccount,
            String videoId,
            String playlistId,
            long positionMs,
            boolean isLive
    ) {
        if (!isEnabled() || !VideoInformation.isVideoId(videoId)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        pendingSwitchHandoff = new SnapshotState(
                oldAccount != null ? oldAccount : "",
                videoId,
                playlistId != null ? playlistId : "",
                isLive ? 0L : Math.max(0L, positionMs),
                true,
                true,
                now
        );
        Utils.runOnMainThreadDelayed(() -> attemptContinueAfterSwitch(0), 250L);
    }

    public static boolean isSwitchHandoffActive() {
        return pendingSwitchHandoff != null;
    }

    public static String getCurrentAccountKey() {
        String key = lastObservedAccount;
        return (key == null || key.isEmpty()) ? "default" : key;
    }

    /**
     * Records live playback coordinates whenever an account is active and playing/open.
     * Detects immediate in-place account changes as well as Activity restarts.
     */
    public static synchronized void observePlayback(@Nullable String currentAccount) {
        if (!isEnabled() || currentAccount == null || currentAccount.isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();

        String prevAccount = lastObservedAccount;
        if (prevAccount != null && !prevAccount.equals(currentAccount)) {
            onAccountChangedLocked(prevAccount, currentAccount, now);
        }
        lastObservedAccount = currentAccount;

        if (now < explicitlyDismissedUntilMs) {
            return;
        }
        if (ShortsPlayerState.isOpen()) {
            return;
        }
        PlayerType type = PlayerType.getCurrent();
        if (type == null || type.isNoneOrHidden() || type == PlayerType.INLINE_MINIMAL) {
            return;
        }
        String videoId = VideoInformation.getVideoId();
        if (!VideoInformation.isVideoId(videoId)) {
            return;
        }
        long pos = Math.max(0L, VideoInformation.getVideoTime());
        boolean playing = VideoState.getCurrent() == VideoState.PLAYING;
        String playlistId = VideoInformation.getPlaylistId();
        lastActivePlayback = new SnapshotState(
                currentAccount,
                videoId,
                playlistId == null ? "" : playlistId,
                pos,
                type == PlayerType.WATCH_WHILE_MINIMIZED,
                playing,
                now
        );
    }

    private static void onAccountChangedLocked(String oldAccount, String newAccount, long now) {
        SnapshotState snap = lastActivePlayback;
        if (snap == null && graceDismissedPlayback != null && (now - softDismissedElapsedMs) <= 3_500L) {
            snap = graceDismissedPlayback;
            explicitlyDismissedUntilMs = 0L;
        }
        graceDismissedPlayback = null;
        if (snap == null || !oldAccount.equals(snap.account)) {
            return;
        }
        if ((now - snap.updatedElapsedMs) > HANDOFF_TTL_MS) {
            return;
        }
        pendingSwitchHandoff = snap;
        final SnapshotState resolvedSnap = snap;
        Logger.printDebug(() -> "Account switch detected (" + oldAccount + " -> " + newAccount
                + "), scheduling playback continuation for " + resolvedSnap.videoId + " at " + resolvedSnap.positionMs + "ms");
        Utils.runOnMainThreadDelayed(() -> attemptContinueAfterSwitch(0), 280L);
    }

    /**
     * Checks after Activity/UI settles if switching accounts stopped/closed the player,
     * and smoothly restores continuous playback at the exact position.
     */
    public static void attemptContinueAfterSwitch(int attempt) {
        SnapshotState handoff = pendingSwitchHandoff;
        if (handoff == null || !isEnabled()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - handoff.updatedElapsedMs > HANDOFF_TTL_MS || now < explicitlyDismissedUntilMs || attempt > 24) {
            if (pendingSwitchHandoff == handoff) {
                pendingSwitchHandoff = null;
            }
            return;
        }

        // If native player is STILL actively playing the exact same video, no intervention is needed yet,
        // wait briefly in case teardown completes late during account reload.
        PlayerType type = PlayerType.getCurrent();
        boolean sameVideoOpen = handoff.videoId.equals(VideoInformation.getVideoId())
                && type != null && !type.isNoneOrHidden() && type != PlayerType.INLINE_MINIMAL;
        if (sameVideoOpen && VideoState.getCurrent() == VideoState.PLAYING) {
            if (attempt >= 8) {
                pendingSwitchHandoff = null;
                return;
            }
            Utils.runOnMainThreadDelayed(() -> attemptContinueAfterSwitch(attempt + 1), RETRY_INTERVAL_MS);
            return;
        }

        Activity activity = Utils.getActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()) {
            Utils.runOnMainThreadDelayed(() -> attemptContinueAfterSwitch(attempt + 1), RETRY_INTERVAL_MS);
            return;
        }

        CommandRouterPatch.CommandRouter router = CommandRouterPatch.getCommandRouter(activity);
        if (router != null) {
            pendingSwitchHandoff = null;
            dispatchResumeCommand(router, handoff);
            return;
        }

        if (attempt >= 6) {
            // CommandRouter unavailable fallback via internal ACTION_VIEW watch URI.
            pendingSwitchHandoff = null;
            try {
                long sec = Math.max(0L, handoff.positionMs / 1000L);
                StringBuilder url = new StringBuilder("https://www.youtube.com/watch?v=").append(handoff.videoId);
                if (!handoff.playlistId.isEmpty()) {
                    url.append("&list=").append(Uri.encode(handoff.playlistId));
                }
                if (sec > 0L) {
                    url.append("&t=").append(sec).append('s');
                }
                android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                        Uri.parse(url.toString()));
                intent.setPackage(activity.getPackageName());
                activity.startActivity(intent);
            } catch (Exception ex) {
                Logger.printException(() -> "Account switch fallback open failed", ex);
            }
            return;
        }

        Utils.runOnMainThreadDelayed(() -> attemptContinueAfterSwitch(attempt + 1), RETRY_INTERVAL_MS);
    }

    private static void dispatchResumeCommand(CommandRouterPatch.CommandRouter router, SnapshotState handoff) {
        try {
            WatchEndpoint.Builder watch = WatchEndpoint.newBuilder().setVideoId(handoff.videoId);
            if (!handoff.playlistId.isEmpty()) {
                watch.setPlaylistId(handoff.playlistId);
            }
            var command = NavigationEndpoint.newBuilder().setWatchEndpoint(watch).build();
            Map<String, Object> context = new HashMap<>();
            if (handoff.wasMinimized) {
                context.put("start_watch_minimized", true);
            }
            context.put("ALLOW_RELOAD", true);
            router.patch_executeCommand(command.toByteArray(), context);

            if (handoff.positionMs > 1_500L) {
                scheduleSeekAfterHandoff(handoff.videoId, handoff.positionMs, 0);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "dispatchResumeCommand failed after account switch", ex);
        }
    }

    private static void scheduleSeekAfterHandoff(String videoId, long positionMs, int pollCount) {
        if (pollCount > 20) {
            return;
        }
        Utils.runOnMainThreadDelayed(() -> {
            if (!videoId.equals(VideoInformation.getVideoId())
                    || PlayerType.getCurrent().isNoneOrHidden()) {
                scheduleSeekAfterHandoff(videoId, positionMs, pollCount + 1);
                return;
            }
            if (Math.abs(VideoInformation.getVideoTime() - positionMs) > 4_000L) {
                VideoInformation.seekTo(positionMs);
            }
        }, 250L);
    }
}
