package com.github.noho501.videocuteditor.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Represents a single highlight range [startTime, endTime] in seconds within a source video.
 */
@Parcelize
data class VideoCut(
    val startTime: Double,
    val endTime: Double,
) : Parcelable {

    val duration: Double
        get() = (endTime - startTime).coerceAtLeast(0.0)

    companion object {
        const val MINIMUM_EDITING_DURATION_SEC: Double = 3.0
    }
}
