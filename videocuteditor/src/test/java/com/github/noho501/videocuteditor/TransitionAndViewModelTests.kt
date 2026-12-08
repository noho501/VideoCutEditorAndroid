package com.github.noho501.videocuteditor

import com.github.noho501.videocuteditor.composition.TransitionFrameCalculator
import com.github.noho501.videocuteditor.composition.TransitionScheduleCalculator
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.ui.VideoCutEditorViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies transition scheduling, all 7 transition frame evaluations, and ViewModel list operations.
 */
class TransitionAndViewModelTests {

    @Test
    fun scheduleClampsOverlapToHalfOfShortestAdjacentClip() {
        val cuts = listOf(
            VideoCut(0.0, 2.0),
            VideoCut(5.0, 6.0), // 1.0s duration -> max overlap is 0.5s
            VideoCut(10.0, 15.0),
        )
        val settings = VideoTransitionSettings.create(VideoTransition.FADE, durationSec = 1.5)

        val schedule = TransitionScheduleCalculator.build(cuts, settings)

        assertEquals(3, schedule.clips.size)
        assertEquals(2, schedule.windows.size)
        assertEquals(500_000L, schedule.windows[0].durationUs)
        assertEquals(500_000L, schedule.windows[1].durationUs)
        assertEquals(0, schedule.clips[0].trackIndex)
        assertEquals(1, schedule.clips[1].trackIndex)
        assertEquals(0, schedule.clips[2].trackIndex)
        assertEquals(7_000_000L, schedule.totalDurationUs)
    }

    @Test
    fun scheduleHasZeroOverlapWhenTransitionIsNone() {
        val cuts = listOf(VideoCut(0.0, 5.0), VideoCut(10.0, 15.0))
        val schedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.NONE, 1.0),
        )

        assertTrue(schedule.windows.isEmpty())
        assertEquals(10_000_000L, schedule.totalDurationUs)
    }

    @Test
    fun transitionFrameCalculatorProducesExpectedMidpointValues() {
        val cuts = listOf(VideoCut(0.0, 5.0), VideoCut(10.0, 15.0))
        val midpointUs = 4_500_000L // Transition window is [4.0s .. 5.0s]

        val fadeSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.FADE, 1.0),
        )
        // Before transition starts, Track 1 is inside a leading gap and must stay fully transparent.
        assertEquals(0f, TransitionFrameCalculator.evaluate(fadeSchedule, trackIndex = 1, 2_000_000L).alpha, 0.001f)
        assertEquals(1f, TransitionFrameCalculator.evaluate(fadeSchedule, trackIndex = 0, 2_000_000L).alpha, 0.001f)

        val fadeTop = TransitionFrameCalculator.evaluate(fadeSchedule, trackIndex = 1, midpointUs)
        val fadeBottom = TransitionFrameCalculator.evaluate(fadeSchedule, trackIndex = 0, midpointUs)
        assertEquals(0.5f, fadeTop.alpha, 0.01f)
        assertEquals(1.0f, fadeBottom.alpha, 0.01f)

        val slideSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.SLIDE, 1.0),
        )
        assertEquals(-0.5f, TransitionFrameCalculator.evaluate(slideSchedule, 0, midpointUs).translationXFraction, 0.01f)
        assertEquals(0.5f, TransitionFrameCalculator.evaluate(slideSchedule, 1, midpointUs).translationXFraction, 0.01f)

        val zoomSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.ZOOM, 1.0),
        )
        assertEquals(1.09f, TransitionFrameCalculator.evaluate(zoomSchedule, 0, midpointUs).scale, 0.01f)
        assertEquals(0.91f, TransitionFrameCalculator.evaluate(zoomSchedule, 1, midpointUs).scale, 0.01f)

        val cubeSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.CUBE, 1.0),
        )
        assertEquals(0.86f, TransitionFrameCalculator.evaluate(cubeSchedule, 0, midpointUs).scale, 0.01f)
        assertEquals(-0.275f, TransitionFrameCalculator.evaluate(cubeSchedule, 0, midpointUs).translationXFraction, 0.01f)

        val glitchSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.GLITCH, 1.0),
        )
        val glitchIn = TransitionFrameCalculator.evaluate(glitchSchedule, 1, midpointUs)
        assertEquals(0.625f, glitchIn.alpha, 0.01f)
        assertTrue(glitchIn.translationXFraction != 0f)
    }

    @Test
    fun viewModelPreservesSelectionAcrossDeleteAndReorder() {
        val vm = VideoCutEditorViewModel()
        vm.initializeIfNeeded(
            initialCuts = listOf(
                VideoCut(0.0, 5.0),
                VideoCut(10.0, 15.0),
                VideoCut(20.0, 25.0),
            ),
            durationSec = 30.0,
        )

        vm.selectCut(1)
        assertTrue(vm.moveCut(fromIndex = 2, toIndex = 0))
        assertEquals(2, vm.selectedCutIndex)
        assertEquals(VideoCut(10.0, 15.0), vm.cuts[2])

        assertTrue(vm.deleteCut(0))
        assertEquals(1, vm.selectedCutIndex)

        assertTrue(vm.deleteCut(1))
        assertNull(vm.selectedCutIndex)
    }

    @Test
    fun overlayAnchorsStayWithinMedia3BoundsForAllTransitions() {
        val cuts = listOf(VideoCut(0.0, 5.0), VideoCut(10.0, 15.0))
        for (transition in VideoTransition.entries) {
            val schedule = TransitionScheduleCalculator.build(
                cuts,
                VideoTransitionSettings.create(transition, 1.0),
            )
            // Sample across the entire [4.0s .. 5.0s] transition window on both tracks.
            for (step in 0..20) {
                val timeUs = 4_000_000L + step * 50_000L
                for (track in 0..1) {
                    val state = TransitionFrameCalculator.evaluate(schedule, track, timeUs)
                    val (bgX, ovX) = TransitionFrameCalculator.computeOverlayAnchors(
                        state.translationXFraction,
                        state.scale,
                    )
                    assertTrue("bgX out of bounds for $transition: $bgX", bgX in -1f..1f)
                    assertTrue("ovX out of bounds for $transition: $ovX", ovX in -1f..1f)
                    assertEquals(
                        state.translationXFraction * 2f,
                        bgX - ovX * state.scale,
                        0.001f,
                    )
                }
            }
        }
    }
}
