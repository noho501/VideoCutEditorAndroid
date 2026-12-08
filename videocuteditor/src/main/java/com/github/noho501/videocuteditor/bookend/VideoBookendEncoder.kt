package com.github.noho501.videocuteditor.bookend

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Offline MediaCodec + EGL14 + MediaMuxer encoder that renders [VideoBookendRenderer] frames
 * into a standalone MP4 clip at exact deterministic frame timestamps.
 */
internal object VideoBookendEncoder {

    suspend fun encode(
        configuration: VideoBookendConfiguration,
        width: Int,
        height: Int,
        fps: Double,
        colorInfo: VideoBookendOutputColor,
        outputFile: File,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.Default) {
        val validated = configuration.validated()
        val evenWidth = ensureEven(width)
        val evenHeight = ensureEven(height)
        val safeFps = if (fps.isFinite() && fps > 0.0) fps.coerceIn(15.0, 120.0) else 30.0
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val renderer = VideoBookendRenderer(validated, evenWidth, evenHeight)
        val frameBitmap = Bitmap.createBitmap(evenWidth, evenHeight, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frameBitmap)

        var codec: MediaCodec? = null
        var glSurface: GlBitmapInputSurface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrackIndex = -1

        try {
            val (configuredCodec, inputSurface) = createConfiguredCodec(
                width = evenWidth,
                height = evenHeight,
                fps = safeFps,
                colorInfo = colorInfo,
            )
            codec = configuredCodec
            glSurface = GlBitmapInputSurface(inputSurface, evenWidth, evenHeight)
            configuredCodec.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()

            fun drain(endOfStream: Boolean) {
                if (endOfStream) {
                    configuredCodec.signalEndOfInputStream()
                }
                while (true) {
                    val outIndex = configuredCodec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) {
                                throw IOException("Encoder output format changed twice.")
                            }
                            videoTrackIndex = muxer.addTrack(configuredCodec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIndex >= 0 -> {
                            val encoded = configuredCodec.getOutputBuffer(outIndex)
                                ?: throw IOException("Encoder output buffer was null.")
                            val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (bufferInfo.size > 0 && !isCodecConfig) {
                                if (!muxerStarted) {
                                    throw IOException("Muxer has not started before frame emission.")
                                }
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(videoTrackIndex, encoded, bufferInfo)
                            }
                            configuredCodec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                return
                            }
                        }
                    }
                }
            }

            val totalFrames = max(1, ceil(validated.duration * safeFps).toInt())
            for (index in 0 until totalFrames) {
                coroutineContext.ensureActive()
                val timestampSec = index.toDouble() / safeFps
                renderer.renderFrame(timestampSec, frameCanvas)
                val ptsNs = (timestampSec * 1_000_000_000.0).roundToLong()
                glSurface.drawBitmap(frameBitmap, ptsNs)
                drain(endOfStream = false)
                if (index % 10 == 0 || index == totalFrames - 1) {
                    onProgress((index + 1).toFloat() / totalFrames.toFloat())
                }
            }

            coroutineContext.ensureActive()
            drain(endOfStream = true)
            onProgress(1f)
            outputFile
        } catch (error: Throwable) {
            runCatching { outputFile.delete() }
            throw error
        } finally {
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching { muxer?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { glSurface?.release() }
            if (!frameBitmap.isRecycled) frameBitmap.recycle()
            renderer.release()
        }
    }

    private fun createConfiguredCodec(
        width: Int,
        height: Int,
        fps: Double,
        colorInfo: VideoBookendOutputColor,
    ): Pair<MediaCodec, android.view.Surface> {
        val bitrate = (width.toLong() * height.toLong() * fps * 0.16)
            .roundToInt()
            .coerceIn(2_000_000, 24_000_000)

        val candidates = if (colorInfo.isHdr) {
            listOf(
                MediaFormat.MIMETYPE_VIDEO_HEVC to colorInfo,
                MediaFormat.MIMETYPE_VIDEO_AVC to VideoBookendOutputColor.SDR_BT709,
            )
        } else {
            listOf(MediaFormat.MIMETYPE_VIDEO_AVC to colorInfo)
        }

        var lastError: Throwable? = null
        for ((mime, targetColor) in candidates) {
            var codec: MediaCodec? = null
            try {
                val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps.roundToInt().coerceAtLeast(1))
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, targetColor.colorStandard)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, targetColor.colorTransfer)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, targetColor.colorRange)
                }
                codec = MediaCodec.createEncoderByType(mime)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = codec.createInputSurface()
                return codec to surface
            } catch (error: Throwable) {
                lastError = error
                runCatching { codec?.release() }
            }
        }
        throw IOException("Unable to configure video encoder for bookend clip.", lastError)
    }

    internal fun ensureEven(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }

    private const val TIMEOUT_US = 10_000L
}
