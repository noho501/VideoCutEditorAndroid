package com.github.noho501.videocuteditor.bookend

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.storage.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Rendered Intro or Outro clip ready to be consumed by both Preview and Export pipelines.
 */
internal data class PreparedBookendClip(
    val videoFile: File,
    val durationSec: Double,
    val audioFile: File? = null,
    val audioDurationUs: Long = 0L,
    val audioVolume: Float = 1f,
    val audioFadeInSec: Double = 0.0,
    val audioFadeOutSec: Double = 0.0,
) {
    val durationUs: Long
        get() = (durationSec * 1_000_000.0).toLong().coerceAtLeast(1L)
}

internal data class PreparedBookends(
    val intro: PreparedBookendClip? = null,
    val outro: PreparedBookendClip? = null,
)

/**
 * Session-owned cache of rendered Intro/Outro MP4 clips and temporary audio files
 * (mirroring iOS `VideoBookendSession`).
 *
 * Cache key includes visual configuration (excluding audio fields), output dimensions,
 * frame rate, and color settings so repeated previews and exports avoid re-rendering.
 */
internal class VideoBookendSession(context: Context) {

    class InvalidBookendAudioException : IOException(
        "Selected bookend audio file does not contain a valid audio track."
    )

    internal data class CacheKey(
        val visualConfiguration: VideoBookendConfiguration,
        val width: Int,
        val height: Int,
        val fpsTenths: Int,
        val colorInfo: VideoBookendOutputColor,
    )

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val videoCache = LinkedHashMap<CacheKey, File>()
    private val managedFiles = mutableListOf<File>()

    suspend fun prepareBookends(
        metadata: VideoMetadata,
        intro: VideoBookendConfiguration?,
        outro: VideoBookendConfiguration?,
        onProgress: (Float) -> Unit = {},
    ): PreparedBookends {
        if (intro == null && outro == null) {
            onProgress(1f)
            return PreparedBookends()
        }
        val evenWidth = VideoBookendEncoder.ensureEven(
            if (metadata.displayWidth > 0) metadata.displayWidth else 1920
        )
        val evenHeight = VideoBookendEncoder.ensureEven(
            if (metadata.displayHeight > 0) metadata.displayHeight else 1080
        )
        val fps = if (metadata.frameRate.isFinite() && metadata.frameRate > 0f) {
            metadata.frameRate.toDouble()
        } else {
            30.0
        }

        val hasBoth = intro != null && outro != null
        val preparedIntro = intro?.let { config ->
            prepareSingle(
                configuration = config,
                width = evenWidth,
                height = evenHeight,
                fps = fps,
                colorInfo = metadata.colorInfo,
                onProgress = { p -> onProgress(if (hasBoth) p * 0.5f else p) },
            )
        }
        val preparedOutro = outro?.let { config ->
            prepareSingle(
                configuration = config,
                width = evenWidth,
                height = evenHeight,
                fps = fps,
                colorInfo = metadata.colorInfo,
                onProgress = { p -> onProgress(if (hasBoth) 0.5f + p * 0.5f else p) },
            )
        }
        onProgress(1f)
        return PreparedBookends(intro = preparedIntro, outro = preparedOutro)
    }

    private suspend fun prepareSingle(
        configuration: VideoBookendConfiguration,
        width: Int,
        height: Int,
        fps: Double,
        colorInfo: VideoBookendOutputColor,
        onProgress: (Float) -> Unit,
    ): PreparedBookendClip {
        val validated = configuration.validated()
        val key = makeCacheKey(validated, width, height, fps, colorInfo)

        val videoFile = mutex.withLock {
            val cached = videoCache[key]
            if (cached != null && cached.exists() && cached.length() > 0L) {
                onProgress(1f)
                cached
            } else {
                val target = newSessionFile("mp4")
                managedFiles += target
                VideoBookendEncoder.encode(
                    configuration = key.visualConfiguration,
                    width = width,
                    height = height,
                    fps = fps,
                    colorInfo = colorInfo,
                    outputFile = target,
                    onProgress = onProgress,
                )
                videoCache[key] = target
                target
            }
        }

        var audioFile: File? = null
        var audioDurationUs = 0L
        val rawAudio = validated.audioData
        if (rawAudio != null && rawAudio.isNotEmpty()) {
            val ext = validated.audioFileExtension.filter { it.isLetterOrDigit() }.ifEmpty { "m4a" }
            val tempAudio = withContext(Dispatchers.IO) {
                val file = newSessionFile(ext)
                file.writeBytes(rawAudio)
                file
            }
            mutex.withLock { managedFiles += tempAudio }
            val probeDuration = withContext(Dispatchers.IO) { probeAudioDurationUs(tempAudio) }
                ?: throw InvalidBookendAudioException()
            audioFile = tempAudio
            audioDurationUs = probeDuration
        }

        return PreparedBookendClip(
            videoFile = videoFile,
            durationSec = validated.duration,
            audioFile = audioFile,
            audioDurationUs = audioDurationUs,
            audioVolume = validated.audioVolume.toFloat(),
            audioFadeInSec = validated.audioFadeIn,
            audioFadeOutSec = validated.audioFadeOut,
        )
    }

    /**
     * Prepares only optional custom audio for instant real-time preview without encoding an MP4
     * or consuming an extra hardware video decoder.
     */
    suspend fun preparePreviewAudio(configuration: VideoBookendConfiguration): Pair<File, Long>? {
        val validated = configuration.validated()
        val rawAudio = validated.audioData ?: return null
        if (rawAudio.isEmpty()) return null
        val ext = validated.audioFileExtension.filter { it.isLetterOrDigit() }.ifEmpty { "m4a" }
        val tempAudio = withContext(Dispatchers.IO) {
            val file = newSessionFile(ext)
            file.writeBytes(rawAudio)
            file
        }
        mutex.withLock { managedFiles += tempAudio }
        val durationUs = withContext(Dispatchers.IO) { probeAudioDurationUs(tempAudio) }
            ?: throw InvalidBookendAudioException()
        return tempAudio to durationUs
    }

    fun release() {
        val filesToDelete = synchronized(managedFiles) {
            val copy = managedFiles.toList()
            managedFiles.clear()
            copy
        }
        videoCache.clear()
        filesToDelete.forEach { runCatching { it.delete() } }
    }

    private fun newSessionFile(extension: String): File {
        val dir = File(VideoCutFileManager.baseDirectory(appContext), SESSION_SUBDIR)
        dir.mkdirs()
        return File(dir, "${UUID.randomUUID()}.$extension")
    }

    private fun probeAudioDurationUs(file: File): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        format.getLong(MediaFormat.KEY_DURATION)
                    } else {
                        0L
                    }
                    return durationUs.coerceAtLeast(1L)
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    companion object {
        private const val SESSION_SUBDIR = "bookend_session"

        internal fun makeCacheKey(
            configuration: VideoBookendConfiguration,
            width: Int,
            height: Int,
            fps: Double,
            colorInfo: VideoBookendOutputColor,
        ): CacheKey = CacheKey(
            visualConfiguration = configuration.visualOnly(),
            width = VideoBookendEncoder.ensureEven(width),
            height = VideoBookendEncoder.ensureEven(height),
            fpsTenths = (fps * 10.0).roundToInt(),
            colorInfo = colorInfo,
        )
    }
}
