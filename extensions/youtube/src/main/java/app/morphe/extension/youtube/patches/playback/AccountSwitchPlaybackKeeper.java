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
import app.morphe.extension.youtube.patches.queue.NativePlaylistQueuePatch;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;
import app.morphe.extension.youtube.shared.VideoState;

/**
 * Preserves ongoing playback position and active queue across YouTube account switches so changing
 * accounts does not restart the video from 0:00 or drop queued videos.
 */
public final class AccountSwitchPlaybackKeeper {

    /**
     * Context key passed to {@link CommandRouterPatch.CommandRouter#patch_executeCommand} and read by
     * {@link PlaybackSessionPatch#prepareWatchDescriptor} so ExoPlayer starts directly at the exact
     * millisecond and restores any active native queue without restarting from 0:00.
     */
    public static final String HANDOFF_CONTEXT = "app.morphe.account_switch_handoff";

    public record HandoffRequest(
            String videoId,
            long positionMs,
            boolean shouldPlay,
            @Nullable PlaybackSessionSnapshot.Queue nativeQueue
    ) {}

    private static final long HANDOFF_TTL_MS = 25_000L;
    private static final long RETRY_INTERVAL_MS = 220L;
    private static final long ZERO_RESET_GUARD_WINDOW_MS = 8_000L;

    static final class SnapshotState {
        final String account;
        final String videoId;
        final String playlistId;
        final long positionMs;
        final boolean wasMinimized;
        final boolean wasPlaying;
        final long updatedElapsedMs;
        @Nullable
        final PlaybackSessionSnapshot.Queue nativeQueue;

        SnapshotState(String account, String videoId, String playlistId, long positionMs,
                      boolean wasMinimized, boolean wasPlaying, long updatedElapsedMs) {
            this(account, videoId, playlistId, positionMs, wasMinimized, wasPlaying, updatedElapsedMs, null);
        }

        SnapshotState(String account, String videoId, String playlistId, long positionMs,
                      boolean wasMinimized, boolean wasPlaying, long updatedElapsedMs,
                      @Nullable PlaybackSessionSnapshot.Queue nativeQueue) {
            this.account = account;
            this.videoId = videoId;
            this.playlistId = playlistId;
            this.positionMs = positionMs;
            this.wasMinimized = wasMinimized;
            this.wasPlaying = wasPlaying;
            this.updatedElapsedMs = updatedElapsedMs;
            this.nativeQueue = nativeQueue;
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
            observePlaybackState(account, PlayerType.getCurrent(), true, null, null, 0L, false, null);
            return;
        }
        PlayerType type = PlayerType.getCurrent();
        if (type == null || type.isNoneOrHidden() || type == PlayerType.INLINE_MINIMAL) {
            observePlaybackState(account, type, false, null, null, 0L, false, null);
            return;
        }
        String videoId = VideoInformation.getVideoId();
        PlaybackSessionSnapshot.Queue capturedQueue = BaseVideoInformation.isVideoId(videoId)
                ? NativePlaylistQueuePatch.captureSessionQueue(videoId)
                : null;
        observePlaybackState(
                account,
                type,
                false,
                videoId,
                VideoInformation.getPlaylistId(),
                VideoInformation.getVideoTime(),
                VideoState.getCurrent() == VideoState.PLAYING,
                capturedQueue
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
        handOffFromSessionSnapshot(oldAccount, videoId, playlistId, positionMs, isLive, null);
    }

    public static synchronized void handOffFromSessionSnapshot(
            String oldAccount,
            String videoId,
            String playlistId,
            long positionMs,
            boolean isLive,
            @Nullable PlaybackSessionSnapshot.Queue nativeQueue
    ) {
        if (!isEnabled() || !BaseVideoInformation.isVideoId(videoId)) {
            return;
        }
        long now = clock.getAsLong();
        long resolvedPos = isLive ? 0L : Math.max(0L, positionMs);
        PlaybackSessionSnapshot.Queue resolvedQueue = nativeQueue;
        SnapshotState existing = lastActivePlayback;
        if (existing != null && videoId.equals(existing.videoId)) {
            if (!isLive && resolvedPos <= 1_500L && existing.positionMs > resolvedPos) {
                resolvedPos = existing.positionMs;
            }
            if (resolvedQueue == null) {
                resolvedQueue = existing.nativeQueue;
            }
        }
        pendingSwitchHandoff = new SnapshotState(
                oldAccount != null ? oldAccount : "",
                videoId,
                playlistId != null ? playlistId : "",
                resolvedPos,
                true,
                true,
                now,
                resolvedQueue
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
        observePlaybackState(currentAccount, type, shortsOpen, videoId, playlistId, positionMs, playing, null);
    }

    static synchronized void observePlaybackState(
            @Nullable String currentAccount,
            @Nullable PlayerType type,
            boolean shortsOpen,
            @Nullable String videoId,
            @Nullable String playlistId,
            long positionMs,
            boolean playing,
            @Nullable PlaybackSessionSnapshot.Queue nativeQueue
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
        PlaybackSessionSnapshot.Queue queueToKeep = nativeQueue;
        String resolvedPlaylistId = playlistId == null ? "" : playlistId;

        // Guard against YouTube zeroing out playback time or clearing the queue during account-switch teardown.
        SnapshotState previous = lastActivePlayback;
        if (previous != null && videoId.equals(previous.videoId)) {
            if (pos <= 1_500L && previous.positionMs > 4_000L
                    && (now - previous.updatedElapsedMs) <= ZERO_RESET_GUARD_WINDOW_MS) {
                pos = previous.positionMs;
            }
            if (queueToKeep == null && previous.nativeQueue != null
                    && (now - previous.updatedElapsedMs) <= HANDOFF_TTL_MS) {
                queueToKeep = previous.nativeQueue;
            }
            if (resolvedPlaylistId.isEmpty() && !previous.playlistId.isEmpty()
                    && (now - previous.updatedElapsedMs) <= ZERO_RESET_GUARD_WINDOW_MS) {
                resolvedPlaylistId = previous.playlistId;
            }
        }

        lastActivePlayback = new SnapshotState(
                currentAccount,
                videoId,
                resolvedPlaylistId,
                pos,
                type == PlayerType.WATCH_WHILE_MINIMIZED,
                playing,
                now,
                queueToKeep
        );
    }

    private static void onAccountChangedLocked(String oldAccount, String newAccount, long now) {
        SnapshotState snap = lastActivePlayback;
        if (snap == null && graceDismissedPlayback != null && (now - softDismissedElapsedMs) <= 3_500L) {
            snap = graceDismissedPlayback;
            explicitlyDismissedUntilMs = 0L;
        }
        // Carry forward an in-flight handoff when switching rapidly across 3+ accounts.
        if (snap == null && pendingSwitchHandoff != null
                && (now - pendingSwitchHandoff.updatedElapsedMs) <= HANDOFF_TTL_MS) {
            snap = pendingSwitchHandoff;
        }
        graceDismissedPlayback = null;
        if (snap == null) {
            return;
        }
        if ((now - snap.updatedElapsedMs) > HANDOFF_TTL_MS) {
            return;
        }
        // Refresh queue snapshot one final time if still attached.
        PlaybackSessionSnapshot.Queue latestQueue = snap.nativeQueue;
        if (latestQueue == null) {
            try {
                latestQueue = NativePlaylistQueuePatch.captureSessionQueue(snap.videoId);
            } catch (Throwable ignored) {
            }
        }
        final SnapshotState resolvedSnap = new SnapshotState(
                newAccount,
                snap.videoId,
                snap.playlistId,
                snap.positionMs,
                snap.wasMinimized,
                snap.wasPlaying,
                now,
                latestQueue
        );
        pendingSwitchHandoff = resolvedSnap;
        lastActivePlayback = resolvedSnap;
        Logger.printDebug(() -> "Account switch detected (" + oldAccount + " -> " + newAccount
                + "), scheduling playback continuation for " + resolvedSnap.videoId
                + " at " + resolvedSnap.positionMs + "ms (queue=" + (resolvedSnap.nativeQueue != null) + ")");
        scheduleDelayed(() -> attemptContinueAfterSwitch(0), 260L);
    }

    /**
     * Checks after Activity/UI settles if switching accounts stopped, closed, or reset the player to 0:00,
     * and smoothly restores continuous playback at the exact position without losing the active queue.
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

        PlayerType type = PlayerType.getCurrent();
        VideoState state = VideoState.getCurrent();
        boolean sameVideoOpen = handoff.videoId.equals(VideoInformation.getVideoId())
                && type != null && !type.isNoneOrHidden() && type != PlayerType.INLINE_MINIMAL;
        if (sameVideoOpen && (state == VideoState.PLAYING || state == VideoState.PAUSED)) {
            long currentPos = VideoInformation.getVideoTime();
            // If YouTube reloaded the same video from 0:00 in place, seek straight back without restarting.
            if (handoff.positionMs > 4_000L && currentPos < 2_500L && VideoInformation.getVideoLength() > 0L) {
                VideoInformation.seekTo(handoff.positionMs);
                if (handoff.nativeQueue != null && NativePlaylistQueuePatch.captureSessionQueue(handoff.videoId) == null) {
                    NativePlaylistQueuePatch.prepareSessionQueue(handoff.nativeQueue, handoff.positionMs);
                }
                pendingSwitchHandoff = null;
                scheduleSeekAfterHandoff(handoff.videoId, handoff.positionMs, 0, 0);
                return;
            }
            if (attempt >= 8) {
                if (handoff.nativeQueue != null && NativePlaylistQueuePatch.captureSessionQueue(handoff.videoId) == null) {
                    NativePlaylistQueuePatch.prepareSessionQueue(handoff.nativeQueue, handoff.positionMs);
                }
                if (handoff.positionMs > 1_500L) {
                    scheduleSeekAfterHandoff(handoff.videoId, handoff.positionMs, 0, 0);
                }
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
                if (handoff.nativeQueue != null) {
                    NativePlaylistQueuePatch.prepareSessionQueue(handoff.nativeQueue, handoff.positionMs);
                }
                long sec = Math.max(0L, handoff.positionMs / 1000L);
                StringBuilder url = new StringBuilder("https://www.youtube.com/watch?v=").append(handoff.videoId);
                if (handoff.nativeQueue == null && !handoff.playlistId.isEmpty()) {
                    url.append("&list=").append(Uri.encode(handoff.playlistId));
                }
                if (sec > 0L) {
                    url.append("&t=").append(sec).append('s');
                }
                android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                        Uri.parse(url.toString()));
                intent.setPackage(activity.getPackageName());
                activity.startActivity(intent);
                if (handoff.positionMs > 1_500L) {
                    scheduleSeekAfterHandoff(handoff.videoId, handoff.positionMs, 0, 0);
                }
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
            if (handoff.positionMs >= 1_000L) {
                watch.setStartTimeSeconds(handoff.positionMs / 1000f);
            }
            if (handoff.nativeQueue == null && !handoff.playlistId.isEmpty()) {
                watch.setPlaylistId(handoff.playlistId);
            }
            var command = NavigationEndpoint.newBuilder().setWatchEndpoint(watch).build();
            Map<String, Object> context = new HashMap<>();
            context.put(HANDOFF_CONTEXT, new HandoffRequest(
                    handoff.videoId,
                    handoff.positionMs,
                    handoff.wasPlaying,
                    handoff.nativeQueue
            ));
            if (handoff.wasMinimized) {
                context.put("start_watch_minimized", true);
            }
            context.put("ALLOW_RELOAD", true);
            router.patch_executeCommand(command.toByteArray(), context);

            if (handoff.positionMs > 1_500L) {
                scheduleSeekAfterHandoff(handoff.videoId, handoff.positionMs, 0, 0);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "dispatchResumeCommand failed after account switch", ex);
        }
    }

    /**
     * Safety-net seek verifier: waits until the player actually reports a loaded duration and active
     * playback state, then corrects any drift back to 0:00 and confirms the seek stuck.
     */
    public static void scheduleSeekAfterHandoff(String videoId, long positionMs, int pollCount, int seekAttempts) {
        if (pollCount > 32 || seekAttempts >= 3) {
            return;
        }
        scheduleDelayed(() -> {
            if (!videoId.equals(VideoInformation.getVideoId())
                    || PlayerType.getCurrent().isNoneOrHidden()) {
                scheduleSeekAfterHandoff(videoId, positionMs, pollCount + 1, seekAttempts);
                return;
            }
            VideoState state = VideoState.getCurrent();
            long length = VideoInformation.getVideoLength();
            if (length <= 0L || (state != VideoState.PLAYING && state != VideoState.PAUSED)) {
                scheduleSeekAfterHandoff(videoId, positionMs, pollCount + 1, seekAttempts);
                return;
            }
            long targetMs = Math.min(positionMs, Math.max(0L, length - 1_000L));
            long currentMs = VideoInformation.getVideoTime();
            if (Math.abs(currentMs - targetMs) > 3_500L) {
                VideoInformation.seekTo(targetMs);
                // Re-verify once after 450ms in case ExoPlayer ignored an early seek during init.
                scheduleSeekAfterHandoff(videoId, targetMs, pollCount + 1, seekAttempts + 1);
            }
        }, seekAttempts == 0 ? 250L : 450L);
    }
}
