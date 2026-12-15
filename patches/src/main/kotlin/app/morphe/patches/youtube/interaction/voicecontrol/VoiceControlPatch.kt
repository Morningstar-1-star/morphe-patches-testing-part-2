/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.patches.youtube.interaction.voicecontrol

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml
import app.morphe.patches.shared.misc.settings.preference.InputType
import app.morphe.patches.shared.misc.settings.preference.ListPreference
import app.morphe.patches.shared.misc.settings.preference.SwitchPreference
import app.morphe.patches.shared.misc.settings.preference.TextPreference
import app.morphe.patches.youtube.misc.extension.sharedExtensionPatch
import app.morphe.patches.youtube.misc.settings.PreferenceScreen
import app.morphe.patches.youtube.misc.settings.settingsPatch
import app.morphe.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE
import app.morphe.patches.youtube.shared.YouTubeActivityOnCreateFingerprint

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/youtube/patches/voicecontrol/VoiceControlController;"

private val voiceControlResourcePatch = patch {
    dependsOn(settingsPatch)

    execute {
        PreferenceScreen.PLAYER.addPreferences(
            SwitchPreference("morphe_voice_control_enabled", summary = true),
            ListPreference("morphe_voice_control_mode"),
            TextPreference(
                key = "morphe_voice_control_wake_word",
                inputType = InputType.TEXT
            )
        )

        resourceXml("AndroidManifest.xml").use { manifest ->
            val permission = "android.permission.RECORD_AUDIO"
            if (manifest.elements("uses-permission").none {
                    it.attribute("android:name") == permission
                }
            ) {
                manifest.root.appendChild("uses-permission") {
                    setAttribute("android:name", permission)
                }
            }
        }
    }
}

@Suppress("unused")
val voiceControlPatch = patch(
    name = "Voice control",
    description = "Adds a hands-free floating microphone for spoken playback, queue, scroll, and search commands."
) {
    dependsOn(
        sharedExtensionPatch,
        voiceControlResourcePatch
    )

    compatibleWith(COMPATIBILITY_YOUTUBE)

    execute {
        YouTubeActivityOnCreateFingerprint.method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->onMainActivityCreate(Landroid/app/Activity;)V"
        )
    }
}
