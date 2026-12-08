package com.github.noho501.videocuteditor

import com.github.noho501.videocuteditor.composition.TransitionFrameCalculator
import com.github.noho501.videocuteditor.composition.TransitionScheduleCalculator
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.GalleryVideoSaver
import com.github.noho501.videocuteditor.ui.VideoCutEditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

        val fadeTop = TransitionFrameCalculator.evaluate(fadeSchedule, trackIndex = 0, midpointUs)
        val fadeBottom = TransitionFrameCalculator.evaluate(fadeSchedule, trackIndex = 1, midpointUs)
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
        val zoomTop = TransitionFrameCalculator.evaluate(zoomSchedule, 0, midpointUs)
        val zoomBottom = TransitionFrameCalculator.evaluate(zoomSchedule, 1, midpointUs)
        assertEquals(1.09f, zoomTop.scale, 0.01f)
        assertEquals(0.5f, zoomTop.alpha, 0.01f)
        assertEquals(0.91f, zoomBottom.scale, 0.01f)
        assertEquals(1.0f, zoomBottom.alpha, 0.01f)

        val cubeSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.CUBE, 1.0),
        )
        assertEquals(0.86f, TransitionFrameCalculator.evaluate(cubeSchedule, 0, midpointUs).scale, 0.01f)
        assertEquals(-0.43f, TransitionFrameCalculator.evaluate(cubeSchedule, 0, midpointUs).translationXFraction, 0.01f)
        assertEquals(0.43f, TransitionFrameCalculator.evaluate(cubeSchedule, 1, midpointUs).translationXFraction, 0.01f)

        val glitchSchedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.GLITCH, 1.0),
        )
        val glitchTop = TransitionFrameCalculator.evaluate(glitchSchedule, 0, midpointUs)
        val glitchBottom = TransitionFrameCalculator.evaluate(glitchSchedule, 1, midpointUs)
        assertEquals(0.375f, glitchTop.alpha, 0.01f)
        assertEquals(1.0f, glitchBottom.alpha, 0.01f)
        assertTrue(glitchTop.translationXFraction != 0f)
        assertEquals(-glitchTop.translationXFraction, glitchBottom.translationXFraction, 0.0001f)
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

    @Test
    fun topTrackDrivesAlphaAcrossOddAndEvenTransitionWindows() {
        val cuts = listOf(
            VideoCut(0.0, 5.0),
            VideoCut(10.0, 15.0),
            VideoCut(20.0, 25.0),
        )
        // Window 0 (Cut 0 [Track 0] -> Cut 1 [Track 1]): [4.0s .. 5.0s], midpoint 4.5s
        // Window 1 (Cut 1 [Track 1] -> Cut 2 [Track 0]): [8.0s .. 9.0s], midpoint 8.5s
        for (transition in listOf(VideoTransition.FADE, VideoTransition.ZOOM, VideoTransition.GLITCH)) {
            val schedule = TransitionScheduleCalculator.build(
                cuts,
                VideoTransitionSettings.create(transition, 1.0),
            )
            // Window 0: Track 0 (top) outgoing fades down, Track 1 (bottom) stays opaque.
            val w0Top = TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, 4_500_000L)
            val w0Bottom = TransitionFrameCalculator.evaluate(schedule, trackIndex = 1, 4_500_000L)
            assertTrue("Expected top track alpha in (0,1) for $transition", w0Top.alpha in 0.05f..0.95f)
            assertEquals(1.0f, w0Bottom.alpha, 0.001f)

            // Window 1: Track 0 (top) incoming fades up, Track 1 (bottom) stays opaque.
            val w1Top = TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, 8_500_000L)
            val w1Bottom = TransitionFrameCalculator.evaluate(schedule, trackIndex = 1, 8_500_000L)
            assertTrue("Expected top track alpha in (0,1) for $transition", w1Top.alpha in 0.05f..0.95f)
            assertEquals(1.0f, w1Bottom.alpha, 0.001f)
        }
    }

    @Test
    fun wipeCompositionBoundsMatchPreviewAcrossIntroAndMultipleCuts() {
        val cuts = listOf(
            VideoCut(0.0, 5.0),
            VideoCut(10.0, 15.0),
            VideoCut(20.0, 25.0),
        )
        val schedule = TransitionScheduleCalculator.buildWithBookends(
            cuts = cuts,
            settings = VideoTransitionSettings.create(VideoTransition.WIPE, 1.0),
            introDurationSec = 3.0,
            outroDurationSec = 2.0,
        )
        // Intro: [0..3s] (Track 0)
        // Cut 0: [3..8s] (Track 0), outgoing wipe [7..8s]
        // Cut 1: [7..12s] (Track 1), bottom track -> never wiped
        // Cut 2: [11..16s] (Track 0), incoming wipe [11..12s]
        val cut0 = schedule.clips[1]
        val cut1 = schedule.clips[2]
        val cut2 = schedule.clips[3]

        // Mid-clip Cut 0 (5.0s composition time, well past 1.0s): must NOT wipe!
        assertEquals(0f to 1f, TransitionFrameCalculator.evaluateCompositionWipeBounds(cut0, VideoTransition.WIPE, 5_000_000L))

        // Outgoing wipe midpoint on Cut 0 (7.5s composition time): minX = 0.5, maxX = 1.0
        val cut0Wipe = TransitionFrameCalculator.evaluateCompositionWipeBounds(cut0, VideoTransition.WIPE, 7_500_000L)
        val previewW0 = TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, 7_500_000L)
        assertEquals(0.5f, cut0Wipe.first, 0.01f)
        assertEquals(1.0f, cut0Wipe.second, 0.01f)
        assertEquals(previewW0.wipeMinX, cut0Wipe.first, 0.001f)
        assertEquals(previewW0.wipeMaxX, cut0Wipe.second, 0.001f)

        // Track 1 (Cut 1, bottom) stays unmasked throughout.
        assertEquals(0f to 1f, TransitionFrameCalculator.evaluateCompositionWipeBounds(cut1, VideoTransition.WIPE, 7_500_000L))
        assertEquals(0f to 1f, TransitionFrameCalculator.evaluateCompositionWipeBounds(cut1, VideoTransition.WIPE, 11_500_000L))

        // Incoming wipe midpoint on Cut 2 (11.5s composition time): minX = 0.0, maxX = 0.5
        val cut2Wipe = TransitionFrameCalculator.evaluateCompositionWipeBounds(cut2, VideoTransition.WIPE, 11_500_000L)
        val previewW1 = TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, 11_500_000L)
        assertEquals(0.0f, cut2Wipe.first, 0.01f)
        assertEquals(0.5f, cut2Wipe.second, 0.01f)
        assertEquals(previewW1.wipeMinX, cut2Wipe.first, 0.001f)
        assertEquals(previewW1.wipeMaxX, cut2Wipe.second, 0.001f)

        // Mid-clip Cut 2 (14.0s composition time): must be full frame (0f..1f), not wiped black!
        assertEquals(0f to 1f, TransitionFrameCalculator.evaluateCompositionWipeBounds(cut2, VideoTransition.WIPE, 14_000_000L))
    }

    @Test
    fun cubeFacesMeetEdgeToEdgeWithoutOverlapAcrossTransition() {
        val cuts = listOf(VideoCut(0.0, 5.0), VideoCut(10.0, 15.0))
        val schedule = TransitionScheduleCalculator.build(
            cuts,
            VideoTransitionSettings.create(VideoTransition.CUBE, 1.0),
        )
        // Sample strictly within the half-open [4.0s .. 5.0s) transition window.
        val sampleTimesUs = (0 until 20).map { 4_000_000L + it * 50_000L } + 4_999_000L
        for (timeUs in sampleTimesUs) {
            val outgoing = TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, timeUs)
            val incoming = TransitionFrameCalculator.evaluate(schedule, trackIndex = 1, timeUs)
            val outgoingRightEdge = outgoing.translationXFraction + outgoing.scale / 2f
            val incomingLeftEdge = incoming.translationXFraction - incoming.scale / 2f
            assertEquals("Cube seam mismatch at ${timeUs}us", outgoingRightEdge, incomingLeftEdge, 0.001f)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelRetainsExportAndGalleryOutcomeAcrossUiReattachment() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val vm = VideoCutEditorViewModel()
            vm.setExporting(exporting = true, progress = 0.62f)
            assertTrue(vm.uiState.value.isExporting)
            assertTrue(vm.uiState.value.isBusy)
            assertEquals(620, vm.uiState.value.exportProgressScaled)

            val fakeFile = File("exported_highlight.mp4")
            val fakeSaver = object : GalleryVideoSaver {
                override suspend fun saveToGallery(sourceFile: File): Result<Unit> = Result.success(Unit)
            }
            vm.saveExportedFileToGallery(
                exportedFile = fakeFile,
                gallerySaver = fakeSaver,
            )
            advanceUntilIdle()

            // Outcome remains available for a recreated Activity until explicitly consumed.
            val pending = vm.gallerySaveOutcome.value
            assertTrue(pending is VideoCutEditorViewModel.GallerySaveOutcome.Saved)
            assertEquals(fakeFile, (pending as VideoCutEditorViewModel.GallerySaveOutcome.Saved).file)

            assertEquals(pending, vm.consumeGallerySaveOutcome())
            assertNull(vm.gallerySaveOutcome.value)

            vm.cancelExport()
            assertFalse(vm.uiState.value.isExporting)
            assertEquals(0, vm.uiState.value.exportProgressScaled)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
