package com.github.noho501.videocuteditor.composition

import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

enum class BookendSlot {
    NONE,
    INTRO,
    OUTRO,
}

/**
 * Scheduled placement of a single clip (highlight cut or Intro/Outro bookend)
 * on the composition timeline.
 */
data class ScheduledClip(
    val index: Int,
    val trackIndex: Int,
    val sourceStartUs: Long,
    val sourceEndUs: Long,
    val timelineStartUs: Long,
    val timelineEndUs: Long,
    val incomingOverlapUs: Long,
    val outgoingOverlapUs: Long,
    val bookendSlot: BookendSlot = BookendSlot.NONE,
) {
    val durationUs: Long get() = timelineEndUs - timelineStartUs
    val isBookend: Boolean get() = bookendSlot != BookendSlot.NONE
}

/**
 * Active overlap window between an outgoing clip and the immediately following incoming clip.
 */
data class TransitionWindow(
    val outgoingClipIndex: Int,
    val incomingClipIndex: Int,
    val outgoingTrackIndex: Int,
    val incomingTrackIndex: Int,
    val startUs: Long,
    val endUs: Long,
) {
    val durationUs: Long get() = endUs - startUs
}

data class TransitionSchedule(
    val clips: List<ScheduledClip>,
    val windows: List<TransitionWindow>,
    val transition: VideoTransition,
    val totalDurationUs: Long,
)

/**
 * Computes clip timelines and clamped transition overlaps across optional Intro,
 * highlight cuts, and optional Outro. Bookend boundaries are always hard cuts.
 */
object TransitionScheduleCalculator {

    private const val MICROS_PER_SECOND = 1_000_000.0

    fun build(
        cuts: List<VideoCut>,
        settings: VideoTransitionSettings,
    ): TransitionSchedule = buildWithBookends(
        cuts = cuts,
        settings = settings,
        introDurationSec = null,
        outroDurationSec = null,
    )

    fun buildWithBookends(
        cuts: List<VideoCut>,
        settings: VideoTransitionSettings,
        introDurationSec: Double? = null,
        outroDurationSec: Double? = null,
    ): TransitionSchedule {
        if (cuts.isEmpty() && introDurationSec == null && outroDurationSec == null) {
            return TransitionSchedule(emptyList(), emptyList(), settings.transition, 0L)
        }

        data class RawClip(
            val startUs: Long,
            val endUs: Long,
            val durationSec: Double,
            val slot: BookendSlot,
            val trackIndex: Int,
        )

        val rawClips = mutableListOf<RawClip>()
        if (introDurationSec != null && introDurationSec.isFinite() && introDurationSec > 0.0) {
            val durUs = max(1L, (introDurationSec * MICROS_PER_SECOND).roundToLong())
            rawClips += RawClip(0L, durUs, introDurationSec, BookendSlot.INTRO, trackIndex = 0)
        }
        cuts.forEachIndexed { cutIdx, cut ->
            val srcStartUs = (cut.startTime * MICROS_PER_SECOND).roundToLong()
            val srcEndUs = (cut.endTime * MICROS_PER_SECOND).roundToLong()
            rawClips += RawClip(
                startUs = srcStartUs,
                endUs = max(srcStartUs + 1L, srcEndUs),
                durationSec = cut.duration,
                slot = BookendSlot.NONE,
                trackIndex = cutIdx % 2,
            )
        }
        if (outroDurationSec != null && outroDurationSec.isFinite() && outroDurationSec > 0.0) {
            val durUs = max(1L, (outroDurationSec * MICROS_PER_SECOND).roundToLong())
            rawClips += RawClip(0L, durUs, outroDurationSec, BookendSlot.OUTRO, trackIndex = 0)
        }

        val overlapsUs = LongArray(rawClips.size)
        if (settings.transition != VideoTransition.NONE) {
            val targetDurationSec = settings.clampedDurationSec
            for (i in 1 until rawClips.size) {
                // Intro/Outro boundaries are hard cuts — never apply transitions across bookends.
                if (rawClips[i].slot != BookendSlot.NONE || rawClips[i - 1].slot != BookendSlot.NONE) {
                    continue
                }
                val prevDuration = rawClips[i - 1].durationSec
                val currDuration = rawClips[i].durationSec
                val overlapSec = max(
                    0.0,
                    min(targetDurationSec, min(prevDuration * 0.5, currDuration * 0.5)),
                )
                overlapsUs[i] = (overlapSec * MICROS_PER_SECOND).roundToLong()
            }
        }

        val clips = mutableListOf<ScheduledClip>()
        val windows = mutableListOf<TransitionWindow>()
        var cursorUs = 0L

        for (i in rawClips.indices) {
            val raw = rawClips[i]
            val clipDurationUs = max(1L, raw.endUs - raw.startUs)
            val incomingUs = overlapsUs[i]
            val outgoingUs = if (i + 1 < overlapsUs.size) overlapsUs[i + 1] else 0L
            val timelineStartUs = max(0L, cursorUs - incomingUs)
            val timelineEndUs = timelineStartUs + clipDurationUs

            clips += ScheduledClip(
                index = i,
                trackIndex = raw.trackIndex,
                sourceStartUs = raw.startUs,
                sourceEndUs = raw.endUs,
                timelineStartUs = timelineStartUs,
                timelineEndUs = timelineEndUs,
                incomingOverlapUs = incomingUs,
                outgoingOverlapUs = outgoingUs,
                bookendSlot = raw.slot,
            )

            if (i > 0 && incomingUs > 0L) {
                windows += TransitionWindow(
                    outgoingClipIndex = i - 1,
                    incomingClipIndex = i,
                    outgoingTrackIndex = rawClips[i - 1].trackIndex,
                    incomingTrackIndex = raw.trackIndex,
                    startUs = timelineStartUs,
                    endUs = timelineStartUs + incomingUs,
                )
            }
            cursorUs = timelineEndUs
        }

        return TransitionSchedule(
            clips = clips,
            windows = windows,
            transition = settings.transition,
            totalDurationUs = cursorUs,
        )
    }
}
