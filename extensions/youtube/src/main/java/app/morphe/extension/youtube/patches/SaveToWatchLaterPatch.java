/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/1274
 * https://github.com/MorpheApp/morphe-patches/pull/4016
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.youtube.patches;

import static app.morphe.extension.shared.StringRef.str;

import com.google.protobuf.MessageLite;

import java.util.List;
import java.util.Map;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.utils.AuthUtils;
import app.morphe.extension.youtube.innertube.PlaylistEdit.PlaylistEditAction;
import app.morphe.extension.youtube.innertube.PlaylistEdit.PlaylistEditActionType;
import app.morphe.extension.youtube.patches.utils.requests.SaveToWatchLaterRequest;
import app.morphe.extension.youtube.settings.Settings;

@SuppressWarnings("unused")
public final class SaveToWatchLaterPatch {

    public static final String WATCH_LATER_PLAYLIST_ID = "WL";

    /**
     * If the player is not active, the layout may break.
     * Use it only when it is guaranteed to be used in situations where the player is active.
     */
    private static volatile SaveToWatchLaterRequest saveToWatchLaterRequest;

    @SuppressWarnings("SameReturnValue")
    public static boolean isPatchIncluded() {
        return false; // Modified during patching.
    }

    /**
     * @return The sanitized redirect playlist ID, or empty string if none/invalid.
     */
    private static String getSanitizedRedirectPlaylistId() {
        String raw = Settings.SAVE_TO_WATCH_LATER_REDIRECT_PLAYLIST_ID.get();
        if (raw == null) return "";
        String clean = raw.trim();
        if (clean.startsWith("VL") && clean.length() > 2) {
            clean = clean.substring(2);
        }
        return WATCH_LATER_PLAYLIST_ID.equals(clean) ? "" : clean;
    }

    /**
     * @return The playlist that Watch later saves are added to.
     */
    public static String getWatchLaterPlaylistId() {
        String redirectId = getSanitizedRedirectPlaylistId();
        return redirectId.isEmpty() ? WATCH_LATER_PLAYLIST_ID : redirectId;
    }

    /**
     * Injection point.
     *
     * @param actions Edit actions of the request.
     * @return The playlist the edit request is sent to.
     */
    public static String getEditPlaylistId(String playlistId, List<MessageLite> actions) {
        try {
            if (FeedVideoActionsPatch.isPatchIncluded()) {
                FeedVideoActionsPatch.onPlaylistEdit(playlistId, actions);
            }

            if (!WATCH_LATER_PLAYLIST_ID.equals(playlistId)) {
                return playlistId;
            }
            String redirectId = getSanitizedRedirectPlaylistId();
            if (redirectId.isEmpty()) {
                return playlistId;
            }

            // Only redirect video additions. Removals reference the
            // video entry of the Watch later playlist and fail with any other playlist.
            for (MessageLite action : actions) {
                if (PlaylistEditAction.parseFrom(action.toByteArray()).getAction()
                        != PlaylistEditActionType.ACTION_ADD_VIDEO) {
                    return playlistId;
                }
            }

            return redirectId;
        } catch (Exception ex) {
            Logger.printException(() -> "getEditPlaylistId failure", ex);
        }

        return playlistId;
    }

    public static void saveVideo(String videoId) {
        // Prevent a new request until the previous (if exists) is not done.
        if (saveToWatchLaterRequest != null && !saveToWatchLaterRequest.fetchIsDone()) {
            return;
        }
        if (AuthUtils.isNotLoggedIn()) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_auth"));
            return;
        }
        if (Utils.isEmpty(videoId)) {
            Utils.showSnackbarShort(str("morphe_queue_manager_check_failed_video_id"));
            return;
        }
        try {
            Utils.runOnBackgroundThread(() -> {
                Map<String, String> headers = AuthUtils.getRequestHeader();
                String redirectId = getSanitizedRedirectPlaylistId();
                saveToWatchLaterRequest = SaveToWatchLaterRequest.fetchRequest(
                        videoId,
                        headers
                );
                Boolean result = saveToWatchLaterRequest.getResult();
                if (result == null && !redirectId.isEmpty()) {
                    // Redirect playlist may have been deleted or belong to a different account; retry WL directly.
                    SaveToWatchLaterRequest fallback = SaveToWatchLaterRequest.fetchForPlaylist(
                            videoId, WATCH_LATER_PLAYLIST_ID, headers);
                    Boolean fallbackResult = fallback.getResult();
                    if (fallbackResult != null) {
                        Settings.SAVE_TO_WATCH_LATER_REDIRECT_PLAYLIST_ID.resetToDefault();
                        Settings.SAVE_TO_WATCH_LATER_REDIRECT_PLAYLIST_TITLE.resetToDefault();
                        Utils.showSnackbarLong(str("morphe_save_to_watch_later_redirect_reset_toast"));
                        return;
                    }
                }
                if (result != null) {
                    Utils.showSnackbarShort(str(result
                            ? "morphe_save_to_watch_later_success_toast"
                            : "morphe_save_to_watch_later_already_exists_toast"));
                } else {
                    String err = saveToWatchLaterRequest.getLastError();
                    if (err != null && !err.isEmpty()) {
                        Utils.showSnackbarLong(err);
                    } else {
                        Utils.showSnackbarShort(str("morphe_save_to_watch_later_error_toast"));
                    }
                    Logger.printDebug(() -> "Could not save video, save to Watch later results are null: " + videoId);
                }
            });
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not fetch save to Watch later request", ex);
            Utils.showSnackbarShort(str("morphe_save_to_watch_later_error_toast"));
        }
    }
}
