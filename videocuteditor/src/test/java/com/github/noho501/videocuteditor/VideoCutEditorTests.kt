package com.github.noho501.videocuteditor

import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.timeline.TimelineCoordinateSpace
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import com.github.noho501.videocuteditor.validation.VideoCutValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * Mirrors all 9 unit tests from iOS VideoCutEditorTests plus formatting coverage.
 */
class VideoCutEditorTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun normalizedCutsClampSortAndMerge() {
        val input = listOf(
            VideoCut(20.0, 25.0),
            VideoCut(-2.0, 2.0),
            VideoCut(1.0, 5.0),
            VideoCut(24.0, 40.0),
            VideoCut(8.0, 8.0),
        )

        val result = VideoCutValidator.normalizedCuts(input, duration = 30.0)

        assertEquals(2, result.size)
        assertEquals(VideoCut(0.0, 5.0), result[0])
        assertEquals(VideoCut(20.0, 30.0), result[1])
    }

    @Test
    fun selectedCutsRemainTheExportRanges() {
        val cuts = listOf(
            VideoCut(15.0, 18.0),
            VideoCut(5.0, 10.0),
        )

        val ranges = VideoCutValidator.clampedCuts(cuts, duration = 20.0)

        assertEquals(cuts, ranges)
    }

    @Test
    fun clampedCutsPreserveDistinctSourceOfTruthEntries() {
        val cuts = listOf(
            VideoCut(5.0, 10.0),
            VideoCut(8.0, 12.0),
        )

        val result = VideoCutValidator.clampedCuts(cuts, duration = 20.0)

        assertEquals(2, result.size)
        assertEquals(cuts, result)
    }

    @Test
    fun normalizedCutsHandleAdjacentAndNonFiniteValues() {
        val cuts = listOf(
            VideoCut(0.0, 1.0),
            VideoCut(1.0, 2.0),
            VideoCut(Double.NaN, 5.0),
            VideoCut(9.0, 20.0),
        )

        val result = VideoCutValidator.normalizedCuts(cuts, duration = 10.0)

        assertEquals(
            listOf(
                VideoCut(0.0, 2.0),
                VideoCut(9.0, 10.0),
            ),
            result,
        )
    }

    @Test
    fun playbackRangesPreserveOverlapAdjacencyDuplicatesAndListOrder() {
        val cuts = listOf(
            VideoCut(8.0, 12.0),
            VideoCut(3.0, 8.0),
            VideoCut(6.0, 10.0),
            VideoCut(6.0, 10.0),
            VideoCut(Double.NaN, 5.0),
            VideoCut(15.0, 40.0),
        )

        val ranges = VideoCutValidator.clampedCuts(cuts, duration = 20.0)

        assertEquals(
            listOf(
                VideoCut(8.0, 12.0),
                VideoCut(3.0, 8.0),
                VideoCut(6.0, 10.0),
                VideoCut(6.0, 10.0),
                VideoCut(15.0, 20.0),
            ),
            ranges,
        )
        assertEquals(22.0, ranges.sumOf { it.endTime - it.startTime }, 0.0001)
    }

    @Test
    fun clampedCutsSupportMoreThanFiftyDistinctEntries() {
        val cuts = (0 until 55).map { VideoCut(it.toDouble(), it.toDouble() + 0.75) }

        val result = VideoCutValidator.clampedCuts(cuts, duration = 60.0)

        assertEquals(55, result.size)
        assertEquals(cuts.first(), result.first())
        assertEquals(cuts.last(), result.last())
    }

    @Test
    fun timelineCoordinateConversionsRemainStableForLongVideo() {
        val coordinateSpace = TimelineCoordinateSpace(
            duration = 3_600.0,
            pixelsPerSecond = 24f,
            viewportWidth = 390f,
        )
        val time = 2_245.375

        val x = coordinateSpace.xPosition(time)
        val offset = coordinateSpace.contentOffset(time)

        assertTrue(abs(coordinateSpace.timeForXPosition(x) - time) < 0.001)
        assertTrue(abs(coordinateSpace.timeForContentOffset(offset) - time) < 0.001)
        assertEquals(86_400f, coordinateSpace.contentWidth, 0.01f)
    }

    @Test
    fun temporaryFilePathAndCleanup() {
        val managedDir = File(tempFolder.root, "VideoCutEditor")
        val outputFile = VideoCutFileManager.makeOutputFile(managedDir)
        assertTrue(outputFile.path.contains("VideoCutEditor"))
        assertEquals("mp4", outputFile.extension)

        outputFile.writeText("test")
        assertTrue(outputFile.exists())

        assertTrue(VideoCutFileManager.remove(managedDir, outputFile).isSuccess)
        assertFalse(outputFile.exists())

        val anotherFile = VideoCutFileManager.makeOutputFile(managedDir)
        anotherFile.writeText("test")
        assertTrue(VideoCutFileManager.clearTemporaryFiles(managedDir).isSuccess)
        assertFalse(anotherFile.exists())
    }

    @Test
    fun cleanupRejectsFilesOutsideManagedDirectory() {
        val managedDir = File(tempFolder.root, "VideoCutEditor")
        val outsideFile = File(tempFolder.root, "unrelated-${UUID.randomUUID()}.tmp")
        outsideFile.writeText("keep")

        val result = VideoCutFileManager.remove(managedDir, outsideFile)

        assertTrue(result.isFailure)
        assertTrue(outsideFile.exists())
    }

    @Test
    fun formattingProducesExpectedTimestamps() {
        assertEquals("00:00.0", VideoCutFormatting.preciseTime(-1.0))
        assertEquals("01:05.3", VideoCutFormatting.preciseTime(65.34))
        assertEquals("01:05", VideoCutFormatting.shortTime(65.34))
        assertEquals("5.0s", VideoCutFormatting.durationSeconds(5.0))
    }
}
