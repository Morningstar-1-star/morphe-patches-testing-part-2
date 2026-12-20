package app.morphe.extension.youtube.patches.playback;

import android.media.AudioManager;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Keeps YouTube playing when another app (browser, video player, etc.) takes audio focus.
 */
@SuppressWarnings("unused")
public final class IgnoreAudioFocusPatch {

    private IgnoreAudioFocusPatch() {
    }

    /**
     * Injection point called at the start of {@code onAudioFocusChange(int)}.
     *
     * @param focusChange The audio focus change constant from {@link AudioManager}.
     * @return {@code true} if the focus loss event should be ignored.
     */
    public static boolean shouldIgnoreAudioFocusChange(int focusChange) {
        if (!Settings.IGNORE_AUDIO_FOCUS.get()) {
            return false;
        }
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            Logger.printDebug(() -> "Ignoring audio focus change: " + focusChange);
            return true;
        }
        return false;
    }
}
