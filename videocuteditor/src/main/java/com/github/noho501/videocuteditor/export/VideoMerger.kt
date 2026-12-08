package com.github.noho501.videocuteditor.export

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.github.noho501.videocuteditor.bookend.PreparedBookends
import com.github.noho501.videocuteditor.composition.TransitionCompositionBuilder
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.DiskSpaceChecker
import com.github.noho501.videocuteditor.storage.StatFsDiskSpaceChecker
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.storage.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Exports a single-pass Media3 [Composition] to an MP4 file with disk space validation,
 * progress polling, and cancellation support.
 */
@OptIn(UnstableApi::class)
internal class VideoMerger(
    context: Context,
    private val diskSpaceChecker: DiskSpaceChecker = StatFsDiskSpaceChecker(),
) {
    class InsufficientDiskSpaceException : IOException(
        "There isn't enough free disk space to merge the selected clips."
    )

    class NoValidVideoException : IOException(
        "There are no valid video clips to merge."
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeTransformer: Transformer? = null

    suspend fun mergeClips(
        sourceUri: Uri,
        cuts: List<VideoCut>,
        metadata: VideoMetadata,
        outputFile: File,
        transitionSettings: VideoTransitionSettings,
        estimatedOutputBytes: Long,
        bookends: PreparedBookends = PreparedBookends(),
        onProgress: (Float) -> Unit,
    ): File {
        if (cuts.isEmpty()) throw NoValidVideoException()

        val targetDir = outputFile.parentFile ?: VideoCutFileManager.baseDirectory(appContext)
        if (!diskSpaceChecker.hasEnoughSpace(targetDir, estimatedOutputBytes)) {
            throw InsufficientDiskSpaceException()
        }

        val built = TransitionCompositionBuilder.build(
            sourceUri = sourceUri,
            cuts = cuts,
            settings = transitionSettings,
            metadata = metadata,
            bookends = bookends,
        )

        VideoCutFileManager.remove(appContext, outputFile)
        outputFile.parentFile?.mkdirs()

        return withContext(Dispatchers.Main.immediate) {
            exportComposition(built.composition, outputFile, onProgress)
        }
    }

    fun cancelMerge() {
        mainHandler.post {
            activeTransformer?.cancel()
            activeTransformer = null
        }
    }

    private suspend fun exportComposition(
        composition: Composition,
        outputFile: File,
        onProgress: (Float) -> Unit,
    ): File = suspendCancellableCoroutine { continuation ->
        val progressHolder = ProgressHolder()
        var finished = false
        var pollRunnable: Runnable? = null

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (finished) return
                finished = true
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                activeTransformer = null
                onProgress(1f)
                if (continuation.isActive) {
                    continuation.resume(outputFile)
                }
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException,
            ) {
                if (finished) return
                finished = true
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                activeTransformer = null
                if (continuation.isActive) {
                    continuation.resumeWithException(exportException)
                }
            }
        }

        val transformer = Transformer.Builder(appContext)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(listener)
            .build()

        activeTransformer = transformer

        pollRunnable = object : Runnable {
            override fun run() {
                if (finished) return
                val state = transformer.getProgress(progressHolder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress((progressHolder.progress / 100f).coerceIn(0f, 1f))
                }
                mainHandler.postDelayed(this, PROGRESS_POLL_INTERVAL_MS)
            }
        }

        continuation.invokeOnCancellation {
            finished = true
            pollRunnable.let { mainHandler.removeCallbacks(it) }
            mainHandler.post {
                transformer.cancel()
                if (activeTransformer === transformer) {
                    activeTransformer = null
                }
            }
        }

        transformer.start(composition, outputFile.absolutePath)
        mainHandler.postDelayed(pollRunnable, PROGRESS_POLL_INTERVAL_MS)
    }

    companion object {
        private const val PROGRESS_POLL_INTERVAL_MS = 100L
    }
}
