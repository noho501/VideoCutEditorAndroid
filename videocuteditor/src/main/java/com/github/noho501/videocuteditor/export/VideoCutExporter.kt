package com.github.noho501.videocuteditor.export

import android.content.Context
import android.net.Uri
import com.github.noho501.videocuteditor.bookend.PreparedBookends
import com.github.noho501.videocuteditor.bookend.VideoBookendSession
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.AndroidVideoMetadataReader
import com.github.noho501.videocuteditor.storage.DiskSpaceChecker
import com.github.noho501.videocuteditor.storage.StatFsDiskSpaceChecker
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.storage.VideoMetadataReader
import com.github.noho501.videocuteditor.validation.VideoCutValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.min

/**
 * Public entry point for exporting selected [VideoCut] ranges into a single MP4 file
 * with optional transitions, audio crossfades, and Intro/Outro title clips.
 */
class VideoCutExporter(
    context: Context,
    private val metadataReader: VideoMetadataReader = AndroidVideoMetadataReader(context.applicationContext),
    diskSpaceChecker: DiskSpaceChecker = StatFsDiskSpaceChecker(),
) {
    sealed class ExportException(message: String) : IOException(message) {
        class MissingVideoTrack : ExportException("The source video doesn't contain a video track.")
        class NoOutputContent : ExportException("Add at least one valid cut before exporting.")
    }

    private val appContext = context.applicationContext
    internal val bookendSession = VideoBookendSession(appContext)
    private val merger = VideoMerger(appContext, diskSpaceChecker)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exportJob: Job? = null

    fun cancel() {
        exportJob?.cancel()
        merger.cancelMerge()
        exportJob = null
    }

    fun release() {
        cancel()
        scope.cancel()
        bookendSession.release()
    }

    fun export(
        sourceUri: Uri,
        cuts: List<VideoCut>,
        outputFile: File,
        onProgress: (Float) -> Unit,
        onComplete: (Result<File>) -> Unit,
    ) {
        export(
            sourceUri = sourceUri,
            cuts = cuts,
            transitionSettings = VideoTransitionSettings(),
            intro = null,
            outro = null,
            outputFile = outputFile,
            onProgress = onProgress,
            onComplete = onComplete,
        )
    }

    fun export(
        sourceUri: Uri,
        cuts: List<VideoCut>,
        transitionSettings: VideoTransitionSettings,
        outputFile: File,
        onProgress: (Float) -> Unit,
        onComplete: (Result<File>) -> Unit,
    ) {
        export(
            sourceUri = sourceUri,
            cuts = cuts,
            transitionSettings = transitionSettings,
            intro = null,
            outro = null,
            outputFile = outputFile,
            onProgress = onProgress,
            onComplete = onComplete,
        )
    }

    fun export(
        sourceUri: Uri,
        cuts: List<VideoCut>,
        transitionSettings: VideoTransitionSettings = VideoTransitionSettings(),
        intro: VideoBookendConfiguration? = null,
        outro: VideoBookendConfiguration? = null,
        outputFile: File,
        onProgress: (Float) -> Unit,
        onComplete: (Result<File>) -> Unit,
    ) {
        cancel()
        exportJob = scope.launch {
            try {
                onProgress(0f)
                val metadata = withContext(Dispatchers.IO) { metadataReader.read(sourceUri) }
                val selectedCuts = VideoCutValidator.clampedCuts(cuts, metadata.durationSec)
                if (selectedCuts.isEmpty()) {
                    throw ExportException.NoOutputContent()
                }
                if (!metadata.hasVideo) {
                    throw ExportException.MissingVideoTrack()
                }

                val hasBookends = intro != null || outro != null
                val bookends: PreparedBookends = if (hasBookends) {
                    bookendSession.prepareBookends(
                        metadata = metadata,
                        intro = intro,
                        outro = outro,
                        onProgress = { p -> onProgress((p * 0.2f).coerceIn(0f, 0.2f)) },
                    )
                } else {
                    PreparedBookends()
                }

                val estimatedBytes = estimateOutputBytes(
                    sourceBytes = metadata.fileSizeBytes,
                    sourceDurationSec = metadata.durationSec,
                    cuts = selectedCuts,
                )

                val exportedFile = merger.mergeClips(
                    sourceUri = sourceUri,
                    cuts = selectedCuts,
                    metadata = metadata,
                    outputFile = outputFile,
                    transitionSettings = transitionSettings,
                    estimatedOutputBytes = estimatedBytes,
                    bookends = bookends,
                    onProgress = { p ->
                        val mapped = if (hasBookends) 0.2f + p * 0.8f else p
                        onProgress(mapped.coerceIn(0f, 1f))
                    },
                )

                onProgress(1f)
                onComplete(Result.success(exportedFile))
            } catch (cancelled: CancellationException) {
                VideoCutFileManager.remove(appContext, outputFile)
                onComplete(Result.failure(cancelled))
            } catch (error: Throwable) {
                VideoCutFileManager.remove(appContext, outputFile)
                onComplete(Result.failure(error))
            } finally {
                exportJob = null
            }
        }
    }

    private fun estimateOutputBytes(
        sourceBytes: Long,
        sourceDurationSec: Double,
        cuts: List<VideoCut>,
    ): Long {
        if (sourceBytes <= 0L || sourceDurationSec <= 0.0) return 0L
        val keptDuration = cuts.sumOf { it.duration }
        val fraction = min(1.0, keptDuration / sourceDurationSec)
        return (sourceBytes * fraction).toLong()
    }
}
