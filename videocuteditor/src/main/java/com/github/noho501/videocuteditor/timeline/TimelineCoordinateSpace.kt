package com.github.noho501.videocuteditor.timeline

import kotlin.math.max
import kotlin.math.min

/**
 * Pure coordinate converter between media time (seconds), track X position (px),
 * and centered-playhead scroll offsets.
 */
data class TimelineCoordinateSpace(
    val duration: Double,
    val pixelsPerSecond: Float,
    val viewportWidth: Float,
) {
    val contentWidth: Float
        get() = max(1f, (max(0.0, duration) * pixelsPerSecond).toFloat())

    val horizontalInset: Float
        get() = max(0f, viewportWidth / 2f)

    fun xPosition(time: Double): Float =
        (clamped(time) * pixelsPerSecond).toFloat()

    fun timeForXPosition(xPosition: Float): Double =
        clamped(xPosition.toDouble() / max(pixelsPerSecond, 0.001f).toDouble())

    fun contentOffset(time: Double): Float =
        xPosition(time) - horizontalInset

    fun timeForContentOffset(contentOffset: Float): Double =
        timeForXPosition(contentOffset + horizontalInset)

    fun clamped(time: Double): Double =
        min(max(if (time.isFinite()) time else 0.0, 0.0), max(duration, 0.0))
}
