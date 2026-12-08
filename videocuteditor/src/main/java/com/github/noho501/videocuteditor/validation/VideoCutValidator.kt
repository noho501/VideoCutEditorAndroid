package com.github.noho501.videocuteditor.validation

import com.github.noho501.videocuteditor.model.VideoCut
import kotlin.math.max
import kotlin.math.min

/**
 * Validates, clamps, normalizes, and enforces editing duration bounds on [VideoCut] lists.
 */
object VideoCutValidator {

    /**
     * Clamps each cut into [0, duration] and drops invalid ranges while preserving list order,
     * duplicates, and overlaps.
     */
    fun clampedCuts(cuts: List<VideoCut>, duration: Double): List<VideoCut> {
        if (!duration.isFinite() || duration <= 0.0) return emptyList()

        return cuts.mapNotNull { cut ->
            if (!cut.startTime.isFinite() || !cut.endTime.isFinite()) return@mapNotNull null
            val start = max(0.0, min(duration, cut.startTime))
            val end = max(0.0, min(duration, cut.endTime))
            if (end > start) VideoCut(startTime = start, endTime = end) else null
        }
    }

    /**
     * Clamps, sorts by start time, and merges adjacent or overlapping cuts.
     */
    fun normalizedCuts(cuts: List<VideoCut>, duration: Double): List<VideoCut> {
        val clamped = clampedCuts(cuts, duration).sortedWith(
            compareBy<VideoCut> { it.startTime }.thenBy { it.endTime }
        )
        if (clamped.isEmpty()) return emptyList()

        val merged = mutableListOf<VideoCut>()
        for (cut in clamped) {
            val last = merged.lastOrNull()
            if (last == null) {
                merged.add(cut)
            } else if (cut.startTime <= last.endTime) {
                merged[merged.lastIndex] = last.copy(endTime = max(last.endTime, cut.endTime))
            } else {
                merged.add(cut)
            }
        }
        return merged
    }

    /**
     * Clamps cuts and expands any cut shorter than [VideoCut.MINIMUM_EDITING_DURATION_SEC]
     * while keeping list order and distinct entries intact.
     */
    fun enforceMinimumDuration(cuts: List<VideoCut>, duration: Double): List<VideoCut> {
        if (!duration.isFinite() || duration < VideoCut.MINIMUM_EDITING_DURATION_SEC) {
            return emptyList()
        }
        return clampedCuts(cuts, duration).map { cut ->
            if (cut.endTime - cut.startTime >= VideoCut.MINIMUM_EDITING_DURATION_SEC) {
                cut
            } else {
                val start = min(cut.startTime, duration - VideoCut.MINIMUM_EDITING_DURATION_SEC)
                VideoCut(
                    startTime = start,
                    endTime = start + VideoCut.MINIMUM_EDITING_DURATION_SEC,
                )
            }
        }
    }
}
