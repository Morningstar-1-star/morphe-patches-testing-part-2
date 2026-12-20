/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/3582
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;

import androidx.annotation.GuardedBy;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.youtube.patches.utils.LocalQueueSheet;
import app.morphe.extension.youtube.patches.utils.requests.ChannelIdRoutes;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

@SuppressWarnings("unused")
public final class LocalQueuePatch {

    private static final AtomicLong NEXT_INSTANCE_ID = new AtomicLong(1L);

    public static final class Item {
        public final long instanceId;
        public final String videoId;
        @Nullable
        public volatile String title;
        @Nullable
        public volatile String author;

        public Item(String videoId, @Nullable String title, @Nullable String author) {
            this(NEXT_INSTANCE_ID.getAndIncrement(), videoId, title, author);
        }

        Item(long instanceId, String videoId, @Nullable String title, @Nullable String author) {
            this.instanceId = instanceId;
            this.videoId = videoId;
            this.title = title;
            this.author = author;
        }
    }

    public static final class QueueSnapshot {
        public final long timestampMs;
        public final String label;
        public final List<Item> items;

        public QueueSnapshot(long timestampMs, String label, List<Item> items) {
            this.timestampMs = timestampMs;
            this.label = label;
            this.items = items;
        }
    }

    private static final int MAX_ITEMS = 200;
    private static final int MAX_HISTORY_QUEUES = 5;
    private static final long HISTORY_SESSION_GAP_MS = 30 * 60 * 1000L;

    /**
     * End of a video is signaled by more than one hook, only the first one may start a video.
     */
    private static final long ADVANCE_GUARD_MILLISECONDS = 5000;

    private static final long END_OF_VIDEO_TOLERANCE_MILLISECONDS = 5000;

    public static final int CONNECTION_TIMEOUT_MILLISECONDS = 5000;

    private static final Object LOCK = new Object();
    @GuardedBy("LOCK")
    private static final List<Item> items = new ArrayList<>();
    @GuardedBy("LOCK")
    private static boolean loaded;
    /**
     * Video ids with a metadata request in progress.
     */
    @GuardedBy("LOCK")
    private static final Set<String> metadataLoading = new HashSet<>();
    private static volatile long lastAdvanceTime;
    private static volatile long lastEmptiedAtMs;
    private static volatile boolean temporaryTagQueueActive;
    private static volatile String activeHistorySessionId = "";
    private static volatile String activeHistoryLabel = "";
    private static volatile long lastHistoryTouchTime;

    @Nullable
    private static volatile Runnable changeListener;
    @Nullable
    private static volatile Consumer<String> metadataListener;

    public static boolean isEnabled() {
        // Playback hooks are installed by Add to queue. A retained setting must not
        // enable this queue when that patch is not included.
        return AddToQueuePatch.isPatchIncluded() && Settings.QUEUE_TYPE.get() == AddToQueuePatch.QueueType.LOCAL;
    }

    private static boolean isPlaybackOverrideActive() {
        if (isEnabled()) {
            return true;
        }
        if (temporaryTagQueueActive) {
            if (size() > 0) {
                return true;
            }
            temporaryTagQueueActive = false;
        }
        return false;
    }

    public static void setListeners(Runnable onChange, Consumer<String> onMetadata) {
        changeListener = onChange;
        metadataListener = onMetadata;
    }

    /**
     * Clears the listeners if they were not replaced by a newer queue sheet.
     */
    public static void clearListeners(Runnable onChange, Consumer<String> onMetadata) {
        if (changeListener == onChange) {
            changeListener = null;
        }
        if (metadataListener == onMetadata) {
            metadataListener = null;
        }
    }

    public static List<Item> getItems() {
        synchronized (LOCK) {
            load();
            return new ArrayList<>(items);
        }
    }

    public static int size() {
        synchronized (LOCK) {
            load();
            return items.size();
        }
    }

    /**
     * @return If the queue is used and has a video to play next.
     */
    public static boolean hasQueuedVideos() {
        return isEnabled() && size() > 0;
    }

    /**
     * Puts a video at the start of the queue so it plays next, or at the end of the queue.
     * A video already in the queue is moved. If nothing is playing and the queue is empty,
     * the video starts playing.
     */
    public static void add(String videoId, boolean playNext) {
        try {
            if (videoId.isEmpty()) {
                return;
            }

            final boolean playNow = PlayerType.getCurrent().isNoneOrHidden() && size() == 0;
            if (playNow) {
                if (!startPlayback(videoId)) {
                    Utils.showSnackbarShort(str("morphe_local_queue_play_failed"));
                }
                return;
            }

            synchronized (LOCK) {
                load();
                if (items.size() >= MAX_ITEMS) {
                    Utils.showSnackbarShort(str("morphe_local_queue_full"));
                    return;
                }
                final int existing = indexOf(videoId);
                String cachedTitle = existing >= 0 ? items.get(existing).title : null;
                String cachedAuthor = existing >= 0 ? items.get(existing).author : null;
                final Item item = new Item(videoId, cachedTitle, cachedAuthor);
                lastEmptiedAtMs = 0L;
                items.add(playNext ? 0 : items.size(), item);
                save();
                recordHistorySnapshotLocked(false, null);
                fetchMetadataIfNeeded(item);
            }

            Utils.showSnackbarShort(str("morphe_queue_added"));
            notifyChanged();
        } catch (Exception ex) {
            Logger.printException(() -> "add failure", ex);
        }
    }

    public static void remove(String videoId) {
        synchronized (LOCK) {
            load();
            if (!items.removeIf(item -> item.videoId.equals(videoId))) return;
            save();
        }
        notifyChanged();
    }

    public static void removeByInstance(long instanceId) {
        synchronized (LOCK) {
            load();
            if (!items.removeIf(item -> item.instanceId == instanceId)) return;
            save();
        }
        notifyChanged();
    }

    /**
     * Moves a video to the position of another video.
     * The change is saved but listeners are not notified, the caller already shows it.
     */
    public static void moveTo(String videoId, String targetVideoId) {
        synchronized (LOCK) {
            load();
            final int from = indexOf(videoId);
            final int to = indexOf(targetVideoId);
            if (from < 0 || to < 0 || from == to) return;
            items.add(to, items.remove(from));
            save();
        }
    }

    public static void moveToInstance(long instanceId, long targetInstanceId) {
        synchronized (LOCK) {
            load();
            final int from = indexOfInstance(instanceId);
            final int to = indexOfInstance(targetInstanceId);
            if (from < 0 || to < 0 || from == to) return;
            items.add(to, items.remove(from));
            save();
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            load();
            if (items.isEmpty() && !temporaryTagQueueActive) return;
            if (!items.isEmpty()) {
                recordHistorySnapshotLocked(false, null);
            }
            items.clear();
            temporaryTagQueueActive = false;
            activeHistorySessionId = "";
            activeHistoryLabel = "";
            save();
        }
        notifyChanged();
    }

    /**
     * Replaces the queue with the upcoming videos from an active Playlist/Watch Later tag or channel filter
     * so pressing Next advances strictly within that filtered group.
     */
    public static void enqueueFilteredTagPlayback(@Nullable String sourceLabel, List<Item> upcomingItems) {
        try {
            synchronized (LOCK) {
                load();
                items.clear();
                int count = Math.min(upcomingItems.size(), MAX_ITEMS);
                for (int i = 0; i < count; i++) {
                    Item src = upcomingItems.get(i);
                    if (src != null && !src.videoId.isEmpty()) {
                        items.add(new Item(src.videoId, src.title, src.author));
                    }
                }
                temporaryTagQueueActive = !items.isEmpty();
                String cleanLabel = (sourceLabel == null || sourceLabel.isEmpty()) ? "Filtered queue" : sourceLabel;
                save();
                if (!items.isEmpty()) {
                    recordHistorySnapshotLocked(true, cleanLabel);
                }
            }
            notifyChanged();
        } catch (Exception ex) {
            Logger.printException(() -> "enqueueFilteredTagPlayback failure", ex);
        }
    }

    public static List<QueueSnapshot> getHistorySnapshots() {
        synchronized (LOCK) {
            return readHistorySnapshotsLocked();
        }
    }

    public static void restoreHistorySnapshot(int index, boolean playFirst) {
        String firstVideoId = null;
        synchronized (LOCK) {
            load();
            List<QueueSnapshot> history = readHistorySnapshotsLocked();
            if (index < 0 || index >= history.size()) return;
            QueueSnapshot chosen = history.get(index);
            if (chosen.items.isEmpty()) return;

            items.clear();
            int start = 0;
            if (playFirst) {
                firstVideoId = chosen.items.get(0).videoId;
                start = 1;
            }
            for (int i = start; i < chosen.items.size() && items.size() < MAX_ITEMS; i++) {
                Item src = chosen.items.get(i);
                items.add(new Item(src.videoId, src.title, src.author));
            }
            temporaryTagQueueActive = true;
            activeHistorySessionId = String.valueOf(chosen.timestampMs);
            activeHistoryLabel = chosen.label;
            lastHistoryTouchTime = System.currentTimeMillis();
            save();
        }
        notifyChanged();
        if (firstVideoId != null && !firstVideoId.isEmpty()) {
            startPlayback(firstVideoId);
            lastAdvanceTime = System.currentTimeMillis();
        }
        Utils.showSnackbarShort(str("morphe_local_queue_history_restored"));
    }

    public static void deleteHistorySnapshot(int index) {
        synchronized (LOCK) {
            List<QueueSnapshot> history = readHistorySnapshotsLocked();
            if (index < 0 || index >= history.size()) return;
            history.remove(index);
            writeHistorySnapshotsLocked(history);
        }
    }

    /**
     * Plays a queued video now and removes it from the queue.
     */
    public static void play(String videoId) {
        if (startPlayback(videoId)) {
            lastAdvanceTime = System.currentTimeMillis();
            remove(videoId);
        } else {
            Utils.showSnackbarShort(str("morphe_local_queue_play_failed"));
        }
    }

    /**
     * Injection point.
     *
     * @return If the navigation to another video was handled and must be canceled.
     */
    public static boolean shouldCancelNavigation(Enum<?> navigationIntent) {
        try {
            if (!isPlaybackOverrideActive()) {
                return false;
            }

            final String name = navigationIntent.name();
            Logger.printDebug(() -> "Navigation intent: " + name);
            final boolean next = "NEXT".equals(name);
            if (!next && !"AUTOPLAY".equals(name) && !"AUTONAV".equals(name)) {
                return false;
            }

            if (!next && isAdvanceGuardActive()) {
                return true;
            }

            return advance();
        } catch (Exception ex) {
            Logger.printException(() -> "shouldCancelNavigation failure", ex);
            return false;
        }
    }

    /**
     * Injection point.
     *
     * @return If the end of the video was handled by starting the next queued video.
     */
    public static boolean shouldCancelEndOfVideo(Enum<?> playerStatus) {
        try {
            if (!isPlaybackOverrideActive() || playerStatus == null || !"ENDED".equals(playerStatus.name())) {
                return false;
            }

            if (Settings.LOOP_VIDEO.get() || LoopVideoPatch.isSleepTimerEndingVideo()
                    || ShortsPlayerState.isOpen()) {
                return false;
            }

            // Ads and Shorts also report the ended state, only the end of the video itself counts.
            final long videoLength = VideoInformation.getVideoLength();
            if (videoLength > 0 && VideoInformation.getVideoTime() + END_OF_VIDEO_TOLERANCE_MILLISECONDS < videoLength) {
                return false;
            }

            if (isAdvanceGuardActive()) {
                return true;
            }

            return advance();
        } catch (Exception ex) {
            Logger.printException(() -> "shouldCancelEndOfVideo failure", ex);
            return false;
        }
    }

    private static boolean isAdvanceGuardActive() {
        return System.currentTimeMillis() - lastAdvanceTime < ADVANCE_GUARD_MILLISECONDS;
    }

    private static boolean advance() {
        final Item next;
        synchronized (LOCK) {
            load();
            if (items.isEmpty()) {
                return false;
            }

            if (!canStartPlayback()) {
                return false;
            }

            next = items.remove(0);
            if (items.isEmpty()) {
                temporaryTagQueueActive = false;
                lastEmptiedAtMs = System.currentTimeMillis();
            }
            save();
        }

        lastAdvanceTime = System.currentTimeMillis();
        if (Utils.isCurrentlyOnMainThread()) {
            return startNext(next);
        }

        // The result is not known yet. The video is put back in the queue if it does not start.
        Utils.runOnMainThread(() -> startNext(next));
        return true;
    }

    private static boolean startNext(Item next) {
        final boolean started = startPlayback(next.videoId);
        if (!started) {
            synchronized (LOCK) {
                items.add(0, next);
                save();
            }
            lastAdvanceTime = 0;
        }
        notifyChanged();
        return started;
    }

    /**
     * The video is started by the running activity. In the background, it starts once the app is shown again.
     */
    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private static boolean canStartPlayback() {
        Activity activity = Utils.getActivity();
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static boolean startPlayback(String videoId) {
        if (!canStartPlayback()) {
            Logger.printDebug(() -> "Cannot start queued video, no running activity");
            return false;
        }

        Logger.printDebug(() -> "Starting queued video: " + videoId);
        return LoadVideoPatch.openUrl("https://www.youtube.com/watch?v=" + videoId, false);
    }

    private static int indexOf(String videoId) {
        for (int i = 0, size = items.size(); i < size; i++) {
            if (items.get(i).videoId.equals(videoId)) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfInstance(long instanceId) {
        for (int i = 0, size = items.size(); i < size; i++) {
            if (items.get(i).instanceId == instanceId) {
                return i;
            }
        }
        return -1;
    }

    @Nullable
    public static String peekNextVideoId() {
        if (!isPlaybackOverrideActive()) {
            return null;
        }
        synchronized (LOCK) {
            load();
            return items.isEmpty() ? null : items.get(0).videoId;
        }
    }

    public static boolean wasRecentlyEmptied() {
        long t = lastEmptiedAtMs;
        return t > 0L && (System.currentTimeMillis() - t) < 30_000L;
    }

    public static void playByInstance(long instanceId) {
        final Item target;
        synchronized (LOCK) {
            load();
            final int index = indexOfInstance(instanceId);
            if (index < 0) {
                return;
            }
            target = items.remove(index);
            if (items.isEmpty()) {
                temporaryTagQueueActive = false;
                lastEmptiedAtMs = System.currentTimeMillis();
            }
            save();
        }

        if (startPlayback(target.videoId)) {
            lastAdvanceTime = System.currentTimeMillis();
        } else {
            synchronized (LOCK) {
                items.add(0, target);
                save();
            }
        }
        notifyChanged();
    }

    public static void onVideoChanged() {
        notifyChanged();
    }

    /**
     * Injection point.
     */
    public static void onUserLeaveHint() {
        try {
            LocalQueueSheet.dismissImmediately();
        } catch (Exception ex) {
            Logger.printException(() -> "onUserLeaveHint failure", ex);
        }
    }

    private static void notifyChanged() {
        Runnable listener = changeListener;
        if (listener != null) {
            Utils.runOnMainThread(listener);
        }
    }

    private static void load() {
        if (loaded) return;
        loaded = true;

        try {
            String saved = Settings.LOCAL_QUEUE_ITEMS.get();
            if (saved.isEmpty()) return;

            JSONArray array = new JSONArray(saved);
            for (int i = 0, length = array.length(); i < length; i++) {
                JSONObject object = array.getJSONObject(i);
                String videoId = object.optString("id");
                if (videoId.isEmpty()) continue;

                String title = object.optString("title");
                String author = object.optString("author");
                items.add(new Item(videoId, title.isEmpty() ? null : title, author.isEmpty() ? null : author));
            }
        } catch (Exception ex) {
            Logger.printException(() -> "load failure", ex);
            items.clear();
        }
    }

    private static void save() {
        try {
            JSONArray array = new JSONArray();
            for (Item item : items) {
                JSONObject object = new JSONObject();
                object.put("id", item.videoId);
                String title = item.title;
                if (title != null) {
                    object.put("title", title);
                }
                String author = item.author;
                if (author != null) {
                    object.put("author", author);
                }
                array.put(object);
            }
            Settings.LOCAL_QUEUE_ITEMS.save(array.toString());
        } catch (Exception ex) {
            Logger.printException(() -> "save failure", ex);
        }
    }

    private static void recordHistorySnapshotLocked(boolean forceNewSession, @Nullable String explicitLabel) {
        if (items.isEmpty()) return;
        try {
            long now = System.currentTimeMillis();
            List<QueueSnapshot> history = readHistorySnapshotsLocked();
            boolean reuseCurrent = !forceNewSession
                    && !activeHistorySessionId.isEmpty()
                    && (now - lastHistoryTouchTime) < HISTORY_SESSION_GAP_MS
                    && !history.isEmpty()
                    && String.valueOf(history.get(0).timestampMs).equals(activeHistorySessionId);

            String label = explicitLabel != null && !explicitLabel.isEmpty()
                    ? explicitLabel
                    : (!activeHistoryLabel.isEmpty() ? activeHistoryLabel : str("morphe_queue_title"));
            List<Item> copy = new ArrayList<>(items.size());
            for (Item it : items) {
                copy.add(new Item(it.videoId, it.title, it.author));
            }
            if (reuseCurrent) {
                QueueSnapshot existing = history.get(0);
                Set<String> seen = new HashSet<>();
                List<Item> merged = new ArrayList<>();
                for (Item it : copy) {
                    if (seen.add(it.videoId)) merged.add(it);
                }
                for (Item prev : existing.items) {
                    if (seen.add(prev.videoId) && merged.size() < MAX_ITEMS) merged.add(prev);
                }
                history.set(0, new QueueSnapshot(existing.timestampMs, label, merged));
            } else {
                activeHistorySessionId = String.valueOf(now);
                activeHistoryLabel = label;
                history.add(0, new QueueSnapshot(now, label, copy));
            }
            lastHistoryTouchTime = now;
            while (history.size() > MAX_HISTORY_QUEUES) {
                history.remove(history.size() - 1);
            }
            writeHistorySnapshotsLocked(history);
        } catch (Exception ex) {
            Logger.printException(() -> "recordHistorySnapshot failure", ex);
        }
    }

    private static List<QueueSnapshot> readHistorySnapshotsLocked() {
        List<QueueSnapshot> result = new ArrayList<>();
        try {
            String raw = Settings.LOCAL_QUEUE_HISTORY.get();
            if (raw.isEmpty()) return result;
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length() && result.size() < MAX_HISTORY_QUEUES; i++) {
                JSONObject snapObj = array.optJSONObject(i);
                if (snapObj == null) continue;
                long ts = snapObj.optLong("ts", 0L);
                String label = snapObj.optString("label", "");
                JSONArray arr = snapObj.optJSONArray("items");
                if (arr == null || arr.length() == 0) continue;
                List<Item> list = new ArrayList<>(arr.length());
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject o = arr.optJSONObject(j);
                    if (o == null) continue;
                    String vid = o.optString("id");
                    if (vid.isEmpty()) continue;
                    String t = o.optString("title");
                    String a = o.optString("author");
                    list.add(new Item(vid, t.isEmpty() ? null : t, a.isEmpty() ? null : a));
                }
                if (!list.isEmpty()) {
                    result.add(new QueueSnapshot(ts, label, list));
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "readHistorySnapshots failure", ex);
        }
        return result;
    }

    private static void writeHistorySnapshotsLocked(List<QueueSnapshot> history) {
        try {
            JSONArray array = new JSONArray();
            int limit = Math.min(history.size(), MAX_HISTORY_QUEUES);
            for (int i = 0; i < limit; i++) {
                QueueSnapshot snap = history.get(i);
                JSONObject snapObj = new JSONObject();
                snapObj.put("ts", snap.timestampMs);
                snapObj.put("label", snap.label);
                JSONArray itemsArr = new JSONArray();
                for (Item item : snap.items) {
                    JSONObject o = new JSONObject();
                    o.put("id", item.videoId);
                    if (item.title != null) o.put("title", item.title);
                    if (item.author != null) o.put("author", item.author);
                    itemsArr.put(o);
                }
                snapObj.put("items", itemsArr);
                array.put(snapObj);
            }
            Settings.LOCAL_QUEUE_HISTORY.save(array.toString());
        } catch (Exception ex) {
            Logger.printException(() -> "writeHistorySnapshots failure", ex);
        }
    }

    /**
     * Fetches the title and channel name of a video, if they are not known and not already being fetched.
     */
    public static void fetchMetadataIfNeeded(Item item) {
        if (item.title != null && item.author != null) return;

        synchronized (LOCK) {
            if (!metadataLoading.add(item.videoId)) return;
        }

        Utils.runOnBackgroundThread(() -> {
            try {
                VideoDetails details = fetchVideoDetails(item.videoId);
                if (details == null) return;

                if (!details.title().isEmpty()) item.title = details.title();
                if (!details.author().isEmpty()) item.author = details.author();
                synchronized (LOCK) {
                    save();
                }

                Consumer<String> listener = metadataListener;
                if (listener != null) {
                    Utils.runOnMainThread(() -> listener.accept(item.videoId));
                }
            } catch (IOException ex) {
                Logger.printInfo(() -> "Could not fetch metadata of: " + item.videoId, ex);
            } catch (Exception ex) {
                Logger.printException(() -> "fetchMetadataIfNeeded failure", ex);
            } finally {
                synchronized (LOCK) {
                    metadataLoading.remove(item.videoId);
                }
            }
        });
    }

    /**
     * Title and channel name of a video. One of them can be empty.
     */
    public record VideoDetails(String title, String author) {
    }

    /**
     * Fetches the title and channel name of a video, without the account.
     *
     * @return The details, or null if the video has neither.
     */
    @Nullable
    public static VideoDetails fetchVideoDetails(String videoId) throws IOException, JSONException {
        JSONObject details = fetchOEmbed(videoId);
        String title;
        String author;
        if (details != null) {
            title = details.optString("title");
            author = details.optString("author_name");
        } else {
            // oEmbed has no title for videos whose uploader disabled embedding.
            details = fetchPlayerDetails(videoId);
            if (details == null) return null;
            title = details.optString("title");
            author = details.optString("author");
        }
        if (title.isEmpty() && author.isEmpty()) return null;
        return new VideoDetails(title, author);
    }

    @Nullable
    private static JSONObject fetchOEmbed(String videoId) throws IOException, JSONException {
        //noinspection CharsetObjectCanBeUsed
        String watchUrl = URLEncoder.encode("https://www.youtube.com/watch?v=" + videoId, "UTF-8");
        HttpURLConnection connection = Requester.openConnection(
                "https://www.youtube.com/oembed?format=json&url=" + watchUrl);
        connection.setConnectTimeout(CONNECTION_TIMEOUT_MILLISECONDS);
        connection.setReadTimeout(CONNECTION_TIMEOUT_MILLISECONDS);
        if (connection.getResponseCode() != Requester.HTTP_STATUS_CODE_SUCCESS) {
            Logger.printDebug(() -> "oEmbed request failed for: " + videoId);
            connection.disconnect();
            return null;
        }
        return Requester.parseJSONObjectAndDisconnect(connection);
    }

    @Nullable
    private static JSONObject fetchPlayerDetails(String videoId) throws IOException, JSONException {
        byte[] requestBody = ChannelIdRoutes.createBody(videoId);
        HttpURLConnection connection = ChannelIdRoutes.getConnection(ChannelIdRoutes.GET_TITLE);
        connection.setFixedLengthStreamingMode(requestBody.length);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(requestBody);
        }
        if (connection.getResponseCode() != Requester.HTTP_STATUS_CODE_SUCCESS) {
            Logger.printDebug(() -> "Player request failed for: " + videoId);
            connection.disconnect();
            return null;
        }
        JSONObject videoDetails = Requester.parseJSONObjectAndDisconnect(connection).optJSONObject("videoDetails");
        if (videoDetails == null) {
            Logger.printDebug(() -> "Player response has no video details for: " + videoId);
        }
        return videoDetails;
    }
}
