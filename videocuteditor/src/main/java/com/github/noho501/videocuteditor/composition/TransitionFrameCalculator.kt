package com.github.noho501.videocuteditor.composition

import com.github.noho501.videocuteditor.model.VideoTransition
import kotlin.math.floor

/**
 * Normalized visual frame parameters for a single track at a given timeline timestamp.
 * [translationXFraction] is expressed in frame widths (-1.0 = full left, +1.0 = full right).
 */
data class TransitionFrameState(
    val alpha: Float = 1f,
    val scale: Float = 1f,
    val translationXFraction: Float = 0f,
    val wipeMinX: Float = 0f,
    val wipeMaxX: Float = 1f,
)

/**
 * Pure math evaluator for all 7 [VideoTransition] modes.
 * Media3's DefaultVideoCompositor draws inputs in reverse index order (Track 1 first, then
 * Track 0 on top), and CutPreviewActivity stacks surfaceTrack0 above surfaceTrack1 to match,
 * so Track 0 is always the top compositing layer in both preview and export.
 */
object TransitionFrameCalculator {

    private const val GLITCH_SLICES = 8
    private const val ZOOM_OUT_SCALE = 1.18f
    private const val ZOOM_IN_START_SCALE = 0.82f
    private const val CUBE_MIN_SCALE = 0.72f
    // (1.0 + CUBE_MIN_SCALE) / 2 = 0.86 keeps outgoing and incoming cube faces touching edge-to-edge
    // with zero overlap across the entire [0..1] transition while staying within Media3 NDC bounds.
    private const val CUBE_SHIFT_FRACTION = 0.86f
    private const val GLITCH_MAX_JITTER_FRACTION = 0.025f

    fun evaluate(
        schedule: TransitionSchedule,
        trackIndex: Int,
        presentationTimeUs: Long,
    ): TransitionFrameState {
        // Hide gap placeholder frames on inactive tracks so they never cover the active track.
        val hasActiveClip = schedule.clips.any { clip ->
            clip.trackIndex == trackIndex &&
                presentationTimeUs >= clip.timelineStartUs &&
                presentationTimeUs < clip.timelineEndUs
        }
        if (!hasActiveClip) return TransitionFrameState(alpha = 0f)

        if (schedule.transition == VideoTransition.NONE) return TransitionFrameState()

        val window = schedule.windows.firstOrNull {
            presentationTimeUs >= it.startUs && presentationTimeUs < it.endUs
        } ?: return TransitionFrameState()

        if (window.durationUs <= 0L) return TransitionFrameState()
        val progress = ((presentationTimeUs - window.startUs).toFloat() / window.durationUs.toFloat())
            .coerceIn(0f, 1f)

        val isIncoming = trackIndex == window.incomingTrackIndex
        val isTopTrack = trackIndex == TOP_TRACK_INDEX

        return when (schedule.transition) {
            VideoTransition.NONE -> TransitionFrameState()
            VideoTransition.FADE -> evaluateFade(progress, isIncoming, isTopTrack)
            VideoTransition.SLIDE -> evaluateSlide(progress, isIncoming)
            VideoTransition.ZOOM -> evaluateZoom(progress, isIncoming, isTopTrack)
            VideoTransition.WIPE -> evaluateWipe(progress, isIncoming, isTopTrack)
            VideoTransition.CUBE -> evaluateCube(progress, isIncoming)
            VideoTransition.GLITCH -> evaluateGlitch(progress, isIncoming, isTopTrack)
        }
    }

    /**
     * Splits an NDC horizontal shift ([-2, +2]) across Media3's background and overlay anchors so
     * both values stay strictly within [-1f, 1f] while achieving `bgX - overlayX * scale == shift`.
     */
    fun computeOverlayAnchors(
        translationXFraction: Float,
        scale: Float,
    ): Pair<Float, Float> {
        val ndcShiftX = translationXFraction * 2f
        val safeScale = scale.coerceAtLeast(0.01f)
        val divisor = 1f + safeScale
        val backgroundAnchorX = (ndcShiftX / divisor).coerceIn(-1f, 1f)
        val overlayAnchorX = (-ndcShiftX / divisor).coerceIn(-1f, 1f)
        return backgroundAnchorX to overlayAnchorX
    }

    /**
     * Evaluates Wipe shader crop bounds from a Media3 composition-timeline timestamp
     * (as received by GlShaderProgram.drawFrame after ExternalTextureManager adds offsetToAddUs).
     */
    fun evaluateCompositionWipeBounds(
        clip: ScheduledClip,
        transition: VideoTransition,
        compositionTimeUs: Long,
    ): Pair<Float, Float> {
        val clipLocalTimeUs = (compositionTimeUs - clip.timelineStartUs).coerceIn(0L, clip.durationUs)
        return evaluateClipWipeBounds(clip, transition, clipLocalTimeUs)
    }

    /** Evaluates Wipe shader crop bounds in clip-local coordinates for a single clip. */
    fun evaluateClipWipeBounds(
        clip: ScheduledClip,
        transition: VideoTransition,
        clipLocalTimeUs: Long,
    ): Pair<Float, Float> {
        if (transition != VideoTransition.WIPE) return 0f to 1f
        val isTopTrack = clip.trackIndex == TOP_TRACK_INDEX
        if (!isTopTrack) return 0f to 1f

        if (clip.incomingOverlapUs > 0L && clipLocalTimeUs < clip.incomingOverlapUs) {
            val progress = (clipLocalTimeUs.toFloat() / clip.incomingOverlapUs.toFloat()).coerceIn(0f, 1f)
            return 0f to progress.coerceAtLeast(0.001f)
        }

        val outgoingStartUs = clip.durationUs - clip.outgoingOverlapUs
        if (clip.outgoingOverlapUs > 0L && clipLocalTimeUs >= outgoingStartUs) {
            val progress = ((clipLocalTimeUs - outgoingStartUs).toFloat() / clip.outgoingOverlapUs.toFloat())
                .coerceIn(0f, 1f)
            return progress to 1f
        }

        return 0f to 1f
    }

    private fun evaluateFade(
        progress: Float,
        isIncoming: Boolean,
        isTopTrack: Boolean,
    ): TransitionFrameState {
        // Keep the bottom track opaque and ramp the top track so alpha compositing never dips to black.
        val alpha = when {
            isTopTrack && isIncoming -> progress
            isTopTrack && !isIncoming -> 1f - progress
            else -> 1f
        }
        return TransitionFrameState(alpha = alpha)
    }

    private fun evaluateSlide(progress: Float, isIncoming: Boolean): TransitionFrameState {
        val translationX = if (isIncoming) 1f - progress else -progress
        return TransitionFrameState(translationXFraction = translationX)
    }

    private fun evaluateZoom(
        progress: Float,
        isIncoming: Boolean,
        isTopTrack: Boolean,
    ): TransitionFrameState {
        // Keep the bottom track opaque and ramp the top track so zoom blending never dips to black.
        val alpha = when {
            isTopTrack && isIncoming -> progress
            isTopTrack && !isIncoming -> 1f - progress
            else -> 1f
        }
        val scale = if (isIncoming) {
            ZOOM_IN_START_SCALE + (1f - ZOOM_IN_START_SCALE) * progress
        } else {
            1f + (ZOOM_OUT_SCALE - 1f) * progress
        }
        return TransitionFrameState(alpha = alpha, scale = scale)
    }

    private fun evaluateWipe(
        progress: Float,
        isIncoming: Boolean,
        isTopTrack: Boolean,
    ): TransitionFrameState {
        if (!isTopTrack) return TransitionFrameState()
        return if (isIncoming) {
            TransitionFrameState(wipeMinX = 0f, wipeMaxX = progress.coerceAtLeast(0.001f))
        } else {
            TransitionFrameState(wipeMinX = progress, wipeMaxX = 1f)
        }
    }

    private fun evaluateCube(progress: Float, isIncoming: Boolean): TransitionFrameState {
        return if (isIncoming) {
            TransitionFrameState(
                scale = CUBE_MIN_SCALE + (1f - CUBE_MIN_SCALE) * progress,
                translationXFraction = CUBE_SHIFT_FRACTION * (1f - progress),
            )
        } else {
            TransitionFrameState(
                alpha = if (progress >= 0.999f) 0f else 1f,
                scale = 1f - (1f - CUBE_MIN_SCALE) * progress,
                translationXFraction = -CUBE_SHIFT_FRACTION * progress,
            )
        }
    }

    private fun evaluateGlitch(
        progress: Float,
        isIncoming: Boolean,
        isTopTrack: Boolean,
    ): TransitionFrameState {
        val sliceIndex = floor(progress * GLITCH_SLICES).toInt().coerceIn(0, GLITCH_SLICES - 1)
        val stepProgress = (sliceIndex + 1).toFloat() / GLITCH_SLICES.toFloat()
        val direction = if (sliceIndex % 2 == 0) 1f else -1f
        val jitter = direction * GLITCH_MAX_JITTER_FRACTION * (1f - stepProgress)

        val alpha = when {
            isTopTrack && isIncoming -> stepProgress
            isTopTrack && !isIncoming -> 1f - stepProgress
            else -> 1f
        }
        val translationX = if (isIncoming) jitter else -jitter
        return TransitionFrameState(alpha = alpha, translationXFraction = translationX)
    }

    internal const val TOP_TRACK_INDEX = 0
}
