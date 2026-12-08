package com.github.noho501.videocuteditor.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Supported visual transitions applied between consecutive cuts during preview and export.
 */
enum class VideoTransition(val displayName: String) {
    NONE("None"),
    FADE("Fade"),
    SLIDE("Slide"),
    ZOOM("Zoom"),
    WIPE("Wipe"),
    CUBE("Cube"),
    GLITCH("Glitch"),
}

/**
 * Configures the transition type and clamped overlap duration in seconds.
 */
@Parcelize
data class VideoTransitionSettings(
    val transition: VideoTransition = VideoTransition.NONE,
    val durationSec: Double = DEFAULT_DURATION_SEC,
) : Parcelable {

    val clampedDurationSec: Double
        get() = durationSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)

    val isEnabled: Boolean
        get() = transition != VideoTransition.NONE

    companion object {
        const val MIN_DURATION_SEC: Double = 0.1
        const val MAX_DURATION_SEC: Double = 2.0
        const val DEFAULT_DURATION_SEC: Double = 0.5

        fun create(
            transition: VideoTransition = VideoTransition.NONE,
            durationSec: Double = DEFAULT_DURATION_SEC,
        ): VideoTransitionSettings = VideoTransitionSettings(
            transition = transition,
            durationSec = durationSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC),
        )
    }
}
