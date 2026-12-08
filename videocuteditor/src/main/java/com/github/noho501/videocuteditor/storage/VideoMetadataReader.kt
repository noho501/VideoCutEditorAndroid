package com.github.noho501.videocuteditor.storage

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.github.noho501.videocuteditor.bookend.VideoBookendOutputColor
import java.io.File

/**
 * Lightweight video stream metadata extracted from a source URI.
 */
data class VideoMetadata(
    val durationSec: Double,
    val displayWidth: Int,
    val displayHeight: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val fileSizeBytes: Long,
    val frameRate: Float = 30f,
    val colorInfo: VideoBookendOutputColor = VideoBookendOutputColor.SDR_BT709,
) {
    val aspectRatio: Float
        get() = if (displayWidth > 0 && displayHeight > 0) {
            displayWidth.toFloat() / displayHeight.toFloat()
        } else {
            16f / 9f
        }
}

interface VideoMetadataReader {
    fun read(uri: Uri): VideoMetadata
}

class AndroidVideoMetadataReader(private val context: Context) : VideoMetadataReader {

    override fun read(uri: Uri): VideoMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            val rawWidth = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull() ?: 0
            val rawHeight = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
            )?.toIntOrNull() ?: 0
            val hasVideo = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO
            ) == "yes" || (rawWidth > 0 && rawHeight > 0)
            val hasAudio = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO
            ) == "yes"
            val retrieverFps = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
            )?.toFloatOrNull()

            val rotated = rotation == 90 || rotation == 270
            val displayWidth = if (rotated) rawHeight else rawWidth
            val displayHeight = if (rotated) rawWidth else rawHeight

            val (extractorFps, colorInfo) = readStreamFormatDetails(uri)
            val resolvedFps = when {
                extractorFps != null && extractorFps.isFinite() && extractorFps > 0f -> extractorFps
                retrieverFps != null && retrieverFps.isFinite() && retrieverFps > 0f -> retrieverFps
                else -> 30f
            }.coerceIn(15f, 120f)

            VideoMetadata(
                durationSec = durationMs / 1000.0,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                fileSizeBytes = queryFileSize(uri),
                frameRate = resolvedFps,
                colorInfo = colorInfo,
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readStreamFormatDetails(uri: Uri): Pair<Float?, VideoBookendOutputColor> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue

                val fps = readFrameRate(format)
                val standard = if (format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                    format.getInteger(MediaFormat.KEY_COLOR_STANDARD)
                } else {
                    VideoBookendOutputColor.COLOR_STANDARD_BT709
                }
                val transfer = if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                    format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                } else {
                    VideoBookendOutputColor.COLOR_TRANSFER_SDR_VIDEO
                }
                val range = if (format.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
                    format.getInteger(MediaFormat.KEY_COLOR_RANGE)
                } else {
                    VideoBookendOutputColor.COLOR_RANGE_LIMITED
                }
                return fps to VideoBookendOutputColor(
                    colorStandard = standard,
                    colorTransfer = transfer,
                    colorRange = range,
                )
            }
            null to VideoBookendOutputColor.SDR_BT709
        } catch (_: Throwable) {
            null to VideoBookendOutputColor.SDR_BT709
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun readFrameRate(format: MediaFormat): Float? {
        if (!format.containsKey(MediaFormat.KEY_FRAME_RATE)) return null
        return runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }
            .recoverCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
            .getOrNull()
    }

    private fun queryFileSize(uri: Uri): Long {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).length() } ?: 0L
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && cursor.moveToFirst()) cursor.getLong(index) else 0L
                } ?: 0L
        }.getOrDefault(0L)
    }
}
