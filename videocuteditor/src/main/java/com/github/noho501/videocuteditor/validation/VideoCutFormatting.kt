package com.github.noho501.videocuteditor.validation

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Formats timestamps and durations consistently across timeline, player overlay, and cut rows.
 */
object VideoCutFormatting {

    /** Formats seconds as MM:SS.d (tenth-of-a-second precision). */
    fun preciseTime(seconds: Double): String {
        val safe = if (seconds.isFinite()) seconds else 0.0
        val tenths = max(0, (safe * 10.0).roundToInt())
        val minutes = tenths / 600
        val wholeSeconds = (tenths / 10) % 60
        val tenth = tenths % 10
        return String.format(Locale.US, "%02d:%02d.%d", minutes, wholeSeconds, tenth)
    }

    /** Formats seconds as MM:SS (nearest whole second). */
    fun shortTime(seconds: Double): String {
        val safe = if (seconds.isFinite()) seconds else 0.0
        val total = max(0, safe.roundToInt())
        val minutes = total / 60
        val remainingSeconds = total % 60
        return String.format(Locale.US, "%02d:%02d", minutes, remainingSeconds)
    }

    /** Formats a duration value as a one-decimal second string (e.g. "5.0s"). */
    fun durationSeconds(seconds: Double): String {
        val safe = if (seconds.isFinite()) max(0.0, seconds) else 0.0
        return String.format(Locale.US, "%.1fs", safe)
    }
}
