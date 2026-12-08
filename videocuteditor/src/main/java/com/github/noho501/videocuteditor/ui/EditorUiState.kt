package com.github.noho501.videocuteditor.ui

import android.view.View
import androidx.annotation.StringRes
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.ui.bookend.BookendLabels
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import kotlin.math.roundToInt

/**
 * Immutable UI state bound directly to `activity_video_cut_editor.xml` via Data Binding.
 */
data class EditorUiState(
    val cutCount: Int = 0,
    val currentTimeSec: Double = 0.0,
    val videoDurationSec: Double = 0.0,
    val isPlaying: Boolean = false,
    val transitionSettings: VideoTransitionSettings = VideoTransitionSettings(),
    val isPreparingPreview: Boolean = false,
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
) {
    val isBusy: Boolean
        get() = isPreparingPreview || isExporting

    val canTapDone: Boolean
        get() = !isBusy

    val timeLabelText: String
        get() = "${VideoCutFormatting.shortTime(currentTimeSec)} / ${VideoCutFormatting.shortTime(videoDurationSec)}"

    val transitionName: String
        get() = transitionSettings.transition.displayName

    @get:StringRes
    val transitionNameRes: Int
        get() = BookendLabels.labelRes(transitionSettings.transition)

    val transitionDurationEnabled: Boolean
        get() = transitionSettings.isEnabled

    val transitionDurationText: String
        get() = VideoCutFormatting.durationSeconds(transitionSettings.clampedDurationSec)

    /** Maps [0.1s..2.0s] to SeekBar progress [0..19]. */
    val transitionSliderProgress: Int
        get() = ((transitionSettings.clampedDurationSec - VideoTransitionSettings.MIN_DURATION_SEC) * 10.0)
            .roundToInt()
            .coerceIn(0, 19)

    val exportProgressScaled: Int
        get() = (exportProgress.coerceIn(0f, 1f) * 1000f).roundToInt()
}

/**
 * Row model bound to `item_video_cut.xml` via Data Binding.
 */
data class CutListItem(
    val index: Int,
    val cut: VideoCut,
    val selected: Boolean,
) {
    val title: String
        get() = "${index + 1}.  ${VideoCutFormatting.shortTime(cut.startTime)} - ${VideoCutFormatting.shortTime(cut.endTime)}"

    val durationText: String
        get() = VideoCutFormatting.durationSeconds(cut.duration)
}

/**
 * Click callbacks exposed to XML Data Binding expressions in [VideoCutEditorActivity].
 */
interface VideoCutEditorHandlers {
    fun onCancelClicked()
    fun onDoneClicked()
    fun onPlayPauseClicked()
    fun onTransitionButtonClicked(anchor: View)
    fun onAddCutClicked()
    fun onPreviewClicked()
    fun onCancelProgressClicked()
}
