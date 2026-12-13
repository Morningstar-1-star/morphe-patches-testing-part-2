/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playback;

import android.app.Activity;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.queue.PlaylistQueueRenderer.NavigationEndpoint;
import app.morphe.extension.shared.innertube.queue.PlaylistQueueRenderer.WatchEndpoint;
import app.morphe.extension.shared.patches.BaseVideoInformation;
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

    @FunctionalInterface
    interface DelayScheduler {
        void postDelayed(Runnable action, long delayMs);
    }

    @FunctionalInterface
    interface PlaybackReader {
        void observeCurrent(String account);
    }

    private static final long HOOK_ACTIVE_DEBOUNCE_MS = 350L;
    private static final long HOOK_COLD_COOLDOWN_MS = 2_000L;
    private static final DelayScheduler DEFAULT_SCHEDULER = (action, delayMs) -> {
        if (Looper.getMainLooper() != null) {
            Utils.runOnMainThreadDelayed(action, delayMs);
        }
    };
    private static final PlaybackReader DEFAULT_PLAYBACK_READER = account -> {
        if (ShortsPlayerState.isOpen()) {
            observePlaybackState(account, PlayerType.getCurrent(), true, null, null, 0L, false);
            return;
        }
        PlayerType type = PlayerType.getCurrent();
        if (type == null || type.isNoneOrHidden() || type == PlayerType.INLINE_MINIMAL) {
            observePlaybackState(account, type, false, null, null, 0L, false);
            return;
        }
        observePlaybackState(
                account,
                type,
                false,
                VideoInformation.getVideoId(),
                VideoInformation.getPlaylistId(),
                VideoInformation.getVideoTime(),
                VideoState.getCurrent() == VideoState.PLAYING
        );
    };

    private static final AtomicBoolean hookCheckScheduled = new AtomicBoolean(false);
    private static volatile DelayScheduler delayScheduler = DEFAULT_SCHEDULER;
    private static volatile LongSupplier clock = SystemClock::elapsedRealtime;
    private static volatile PlaybackReader playbackReader = DEFAULT_PLAYBACK_READER;
    private static volatile long nextActiveHookCheckMs = Long.MIN_VALUE;
    private static volatile long nextColdHookCheckMs = Long.MIN_VALUE;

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

    private static volatile Boolean enabledOverrideForTest;

    static void setTestHooks(@Nullable DelayScheduler scheduler, @Nullable LongSupplier testClock) {
        delayScheduler = scheduler != null ? scheduler : DEFAULT_SCHEDULER;
        clock = testClock != null ? testClock : SystemClock::elapsedRealtime;
    }

    static void setEnabledForTest(@Nullable Boolean enabled) {
        enabledOverrideForTest = enabled;
    }

    static synchronized void resetForTest() {
        hookCheckScheduled.set(false);
        nextActiveHookCheckMs = Long.MIN_VALUE;
        nextColdHookCheckMs = Long.MIN_VALUE;
        lastActivePlayback = null;
        pendingSwitchHandoff = null;
        graceDismissedPlayback = null;
        lastObservedAccount = null;
        explicitlyDismissedUntilMs = 0L;
        softDismissedElapsedMs = 0L;
    }

    private static boolean scheduleDelayed(Runnable action, long delayMs) {
        DelayScheduler scheduler = delayScheduler;
        if (scheduler == DEFAULT_SCHEDULER && Looper.getMainLooper() == null) {
            return false;
        }
        scheduler.postDelayed(action, delayMs);
        return true;
    }

    /**
     * Called from the native current-account getter hook ({@code attachAccount}).
     * Must NEVER call back into {@code accountSupplier} synchronously because the getter hook
     * sits at instruction 0 of the underlying native getter.
     */
    public static void onAccountProviderAttached(boolean providerChanged, Supplier<String> accountSupplier) {
        if (!isEnabled() || accountSupplier == null) {
            return;
        }
        long now = clock.getAsLong();
        SnapshotState active = lastActivePlayback;
        boolean hasRecentPlayback = active != null
                && (now - active.updatedElapsedMs) <= HANDOFF_TTL_MS
                && now >= explicitlyDismissedUntilMs;
        boolean needColdIdentity = lastObservedAccount == null;

        if (!hasRecentPlayback && !needColdIdentity && !providerChanged) {
            return;
        }
        if (hasRecentPlayback && !providerChanged && now < nextActiveHookCheckMs) {
            return;
        }
        if (!hasRecentPlayback && now < nextColdHookCheckMs) {
            return;
        }
        if (!hookCheckScheduled.compareAndSet(false, true)) {
            return;
        }

        long delayMs;
        if (hasRecentPlayback) {
            nextActiveHookCheckMs = now + HOOK_ACTIVE_DEBOUNCE_MS;
            delayMs = 90L;
        } else {
            nextColdHookCheckMs = now + HOOK_COLD_COOLDOWN_MS;
            delayMs = 150L;
        }

        boolean posted = scheduleDelayed(() -> {
            try {
                observePlayback(accountSupplier.get());
            } catch (Exception ex) {
                Logger.printException(() -> "Deferred account check failed", ex);
            } finally {
                hookCheckScheduled.set(false);
            }
        }, delayMs);
        if (!posted) {
            hookCheckScheduled.set(false);
        }
    }

    public static boolean isEnabled() {
        Boolean override = enabledOverrideForTest;
        return override != null ? override : Settings.KEEP_PLAYING_ON_ACCOUNT_SWITCH.get();
    }

    /**
     * Explicit user dismissal (swipe-to-dismiss touch release or user close action).
     * Holds a brief grace copy in case YouTube fires dismissal right as an account switch occurs.
     */
    public static synchronized void onUserDismissedPlayer() {
        long now = clock.getAsLong();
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
        if (!isEnabled() || !BaseVideoInformation.isVideoId(videoId)) {
            return;
        }
        long now = clock.getAsLong();
        pendingSwitchHandoff = new SnapshotState(
                oldAccount != null ? oldAccount : "",
                videoId,
                playlistId != null ? playlistId : "",
                isLive ? 0L : Math.max(0L, positionMs),
                true,
                true,
                now
        );
        scheduleDelayed(() -> attemptContinueAfterSwitch(0), 250L);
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
        playbackReader.observeCurrent(currentAccount);
    }

    static synchronized void observePlaybackState(
            @Nullable String currentAccount,
            @Nullable PlayerType type,
            boolean shortsOpen,
            @Nullable String videoId,
            @Nullable String playlistId,
            long positionMs,
            boolean playing
    ) {
        if (!isEnabled() || currentAccount == null || currentAccount.isEmpty()) {
            return;
        }
        long now = clock.getAsLong();

        String prevAccount = lastObservedAccount;
        if (prevAccount != null && !prevAccount.equals(currentAccount)) {
            onAccountChangedLocked(prevAccount, currentAccount, now);
        }
        lastObservedAccount = currentAccount;

        if (now < explicitlyDismissedUntilMs) {
            return;
        }
        if (shortsOpen) {
            return;
        }
        if (type == null || type.isNoneOrHidden() || type == PlayerType.INLINE_MINIMAL) {
            return;
        }
        if (!BaseVideoInformation.isVideoId(videoId)) {
            return;
        }
        long pos = Math.max(0L, positionMs);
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
        scheduleDelayed(() -> attemptContinueAfterSwitch(0), 280L);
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
        long now = clock.getAsLong();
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
            scheduleDelayed(() -> attemptContinueAfterSwitch(attempt + 1), RETRY_INTERVAL_MS);
            return;
        }

        Activity activity = Utils.getActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()) {
            scheduleDelayed(() -> attemptContinueAfterSwitch(attempt + 1), RETRY_INTERVAL_MS);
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

        scheduleDelayed(() -> attemptContinueAfterSwitch(attempt + 1), RETRY_INTERVAL_MS);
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
        scheduleDelayed(() -> {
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
