package com.github.noho501.videocuteditor.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.activity.result.contract.ActivityResultContract
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.storage.BookendTransferStore
import kotlinx.parcelize.Parcelize
import java.io.File

/**
 * Input payload used to launch [VideoCutEditorActivity].
 *
 * All new Intro/Outro properties have default values so existing 1.0.x call sites remain
 * 100% source- and binary-compatible.
 *
 * @property videoUri Source video URI to edit.
 * @property cuts Optional initial highlight cuts in seconds.
 * @property autoSaveToGallery When true (default), saves the exported MP4 to the device Gallery
 * and displays the saved confirmation dialog before finishing.
 * @property introEnabled Enables or disables the Intro feature independently.
 * @property outroEnabled Enables or disables the Outro feature independently.
 * @property hasInitialIntro True when the host supplies an explicit initial Intro (including `null`).
 * When false, the editor loads the last saved Intro preference if available.
 * @property hasInitialOutro True when the host supplies an explicit initial Outro (including `null`).
 * When false, the editor loads the last saved Outro preference if available.
 * @property introTransferToken Internal transfer token created via [create] for large Intro payloads.
 * @property outroTransferToken Internal transfer token created via [create] for large Outro payloads.
 */
@Parcelize
data class VideoCutEditorInput(
    val videoUri: Uri,
    val cuts: List<VideoCut> = emptyList(),
    val autoSaveToGallery: Boolean = true,
    val introEnabled: Boolean = true,
    val outroEnabled: Boolean = true,
    val hasInitialIntro: Boolean = false,
    val hasInitialOutro: Boolean = false,
    val introTransferToken: String? = null,
    val outroTransferToken: String? = null,
) : Parcelable {
    companion object {
        /**
         * Builds a [VideoCutEditorInput] with optional initial Intro and Outro configurations,
         * storing raw image/audio bytes safely outside Binder extras.
         */
        fun create(
            context: Context,
            videoUri: Uri,
            cuts: List<VideoCut> = emptyList(),
            autoSaveToGallery: Boolean = true,
            introEnabled: Boolean = true,
            outroEnabled: Boolean = true,
            initialIntro: VideoBookendConfiguration? = null,
            initialOutro: VideoBookendConfiguration? = null,
            useSavedPreferencesWhenNull: Boolean = true,
        ): VideoCutEditorInput {
            val explicitIntro = !useSavedPreferencesWhenNull || initialIntro != null
            val explicitOutro = !useSavedPreferencesWhenNull || initialOutro != null
            return VideoCutEditorInput(
                videoUri = videoUri,
                cuts = cuts,
                autoSaveToGallery = autoSaveToGallery,
                introEnabled = introEnabled,
                outroEnabled = outroEnabled,
                hasInitialIntro = explicitIntro,
                hasInitialOutro = explicitOutro,
                introTransferToken = initialIntro?.let { BookendTransferStore.write(context, it) },
                outroTransferToken = initialOutro?.let { BookendTransferStore.write(context, it) },
            )
        }
    }
}

/**
 * Rich result returned by [VideoCutEditorResultContract], including the exported MP4 file
 * and the latest Intro/Outro configurations (including `null` when removed).
 */
data class VideoCutEditorResult(
    val outputFile: File?,
    val intro: VideoBookendConfiguration?,
    val outro: VideoBookendConfiguration?,
)

/**
 * Activity Result API contract that launches [VideoCutEditorActivity] and returns the exported
 * MP4 [File] on success, or null if the user cancelled.
 */
class VideoCutEditorContract : ActivityResultContract<VideoCutEditorInput, File?>() {

    override fun createIntent(context: Context, input: VideoCutEditorInput): Intent =
        VideoCutEditorActivity.createIntent(context = context, input = input)

    override fun parseResult(resultCode: Int, intent: Intent?): File? {
        if (resultCode != Activity.RESULT_OK) return null
        return VideoCutEditorActivity.parseOutputFile(intent)
    }
}

/**
 * Extended Activity Result API contract returning the exported MP4 [File] together with the
 * updated Intro and Outro configurations (including `null` when removed).
 */
class VideoCutEditorResultContract(
    private val context: Context,
) : ActivityResultContract<VideoCutEditorInput, VideoCutEditorResult?>() {

    override fun createIntent(context: Context, input: VideoCutEditorInput): Intent =
        VideoCutEditorActivity.createIntent(context = context, input = input)

    override fun parseResult(resultCode: Int, intent: Intent?): VideoCutEditorResult? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        return VideoCutEditorActivity.parseEditorResult(context, intent)
    }
}
