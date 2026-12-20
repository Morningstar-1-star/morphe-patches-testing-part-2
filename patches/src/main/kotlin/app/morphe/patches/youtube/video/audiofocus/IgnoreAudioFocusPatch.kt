package app.morphe.patches.youtube.video.audiofocus

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import app.morphe.patches.shared.misc.settings.preference.SwitchPreference
import app.morphe.patches.youtube.misc.extension.sharedExtensionPatch
import app.morphe.patches.youtube.misc.settings.PreferenceScreen
import app.morphe.patches.youtube.misc.settings.settingsPatch
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/youtube/patches/playback/IgnoreAudioFocusPatch;"

private object OnAudioFocusChangeFingerprint : Fingerprint(
    name = "onAudioFocusChange",
    returnType = "V",
    parameters = listOf("I"),
    custom = { _, classDef ->
        !classDef.type.startsWith("Lapp/morphe/") &&
            classDef.interfaces.contains("Landroid/media/AudioManager\$OnAudioFocusChangeListener;")
    }
)

@Suppress("unused")
val ignoreAudioFocusPatch = patch(
    name = "Ignore audio focus",
    description = "Adds an option to keep YouTube playing when another app (such as a browser) plays audio or video."
) {
    dependsOn(
        sharedExtensionPatch,
        settingsPatch
    )

    compatibleWith(COMPATIBILITY_YOUTUBE)

    execute {
        PreferenceScreen.VIDEO_PLAYBACK.addPreferences(
            SwitchPreference("morphe_ignore_audio_focus")
        )

        OnAudioFocusChangeFingerprint.matchAll().forEach { match ->
            match.method.addInstructions(
                0,
                """
                    invoke-static { p1 }, $EXTENSION_CLASS->shouldIgnoreAudioFocusChange(I)Z
                    move-result v0
                    if-eqz v0, :handle_audio_focus
                    return-void
                    :handle_audio_focus
                    nop
                """
            )
        }
    }
}
