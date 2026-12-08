package com.github.noho501.videocuteditor.composition

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Applies linear audio fade-in and fade-out ramps across a clip's incoming and outgoing
 * transition overlaps so overlapping tracks crossfade smoothly.
 */
@OptIn(UnstableApi::class)
internal class TransitionAudioProcessor(
    private val clipDurationUs: Long,
    private val incomingOverlapUs: Long,
    private val outgoingOverlapUs: Long,
) : BaseAudioProcessor() {

    private var processedFrames: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (incomingOverlapUs <= 0L && outgoingOverlapUs <= 0L) {
            return AudioFormat.NOT_SET
        }
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, outputBuffer, channels, sampleRate)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, outputBuffer, channels, sampleRate)
            else -> outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }

    override fun onFlush() {
        processedFrames = 0L
    }

    override fun onReset() {
        processedFrames = 0L
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        sampleRate: Int,
    ) {
        val frameBytes = channels * 2
        while (input.remaining() >= frameBytes) {
            val gain = gainForFrame(processedFrames, sampleRate)
            for (ch in 0 until channels) {
                val sample = input.short
                val scaled = (sample * gain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                output.putShort(scaled)
            }
            processedFrames++
        }
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        sampleRate: Int,
    ) {
        val frameBytes = channels * 4
        while (input.remaining() >= frameBytes) {
            val gain = gainForFrame(processedFrames, sampleRate)
            for (ch in 0 until channels) {
                val sample = input.float
                output.putFloat((sample * gain).coerceIn(-1f, 1f))
            }
            processedFrames++
        }
    }

    internal fun gainForFrame(frameIndex: Long, sampleRate: Int): Float {
        val timeUs = (frameIndex * 1_000_000L) / sampleRate
        var gain = 1f
        if (incomingOverlapUs > 0L && timeUs < incomingOverlapUs) {
            gain *= (timeUs.toFloat() / incomingOverlapUs.toFloat()).coerceIn(0f, 1f)
        }
        val outgoingStartUs = clipDurationUs - outgoingOverlapUs
        if (outgoingOverlapUs > 0L && timeUs > outgoingStartUs) {
            val remainingUs = (clipDurationUs - timeUs).coerceAtLeast(0L)
            gain *= (remainingUs.toFloat() / outgoingOverlapUs.toFloat()).coerceIn(0f, 1f)
        }
        return gain
    }
}

/**
 * Silences PCM audio samples on inactive gap filler clips so they never leak audio in preview.
 */
@OptIn(UnstableApi::class)
internal class MuteAudioProcessor : BaseAudioProcessor() {

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val outputBuffer = replaceOutputBuffer(remaining)
        for (i in 0 until remaining) {
            outputBuffer.put(0)
        }
        inputBuffer.position(inputBuffer.limit())
        outputBuffer.flip()
    }
}

/**
 * Applies volume scaling plus linear fade-in and fade-out ramps for an Intro/Outro custom audio clip.
 */
@OptIn(UnstableApi::class)
internal class BookendAudioProcessor(
    private val audioDurationUs: Long,
    volume: Float,
    fadeInUs: Long,
    fadeOutUs: Long,
) : BaseAudioProcessor() {

    private val clampedVolume: Float = volume.coerceIn(0f, 1f)
    private val clampedFadeInUs: Long = fadeInUs.coerceIn(0L, (audioDurationUs / 2L).coerceAtLeast(0L))
    private val clampedFadeOutUs: Long = fadeOutUs.coerceIn(0L, (audioDurationUs / 2L).coerceAtLeast(0L))
    private var processedFrames: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (clampedVolume >= 0.9999f && clampedFadeInUs <= 0L && clampedFadeOutUs <= 0L) {
            return AudioFormat.NOT_SET
        }
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, outputBuffer, channels, sampleRate)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, outputBuffer, channels, sampleRate)
            else -> outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }

    override fun onFlush() {
        processedFrames = 0L
    }

    override fun onReset() {
        processedFrames = 0L
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        sampleRate: Int,
    ) {
        val frameBytes = channels * 2
        while (input.remaining() >= frameBytes) {
            val gain = gainForFrame(processedFrames, sampleRate)
            for (ch in 0 until channels) {
                val sample = input.short
                val scaled = (sample * gain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                output.putShort(scaled)
            }
            processedFrames++
        }
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        sampleRate: Int,
    ) {
        val frameBytes = channels * 4
        while (input.remaining() >= frameBytes) {
            val gain = gainForFrame(processedFrames, sampleRate)
            for (ch in 0 until channels) {
                val sample = input.float
                output.putFloat((sample * gain).coerceIn(-1f, 1f))
            }
            processedFrames++
        }
    }

    internal fun gainForFrame(frameIndex: Long, sampleRate: Int): Float {
        val timeUs = (frameIndex * 1_000_000L) / sampleRate
        val fadeInFactor = if (clampedFadeInUs > 0L) {
            (timeUs.toFloat() / clampedFadeInUs.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        val fadeOutFactor = if (clampedFadeOutUs > 0L) {
            val remainingUs = (audioDurationUs - timeUs).coerceAtLeast(0L)
            (remainingUs.toFloat() / clampedFadeOutUs.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        return clampedVolume * minOf(fadeInFactor, fadeOutFactor)
    }
}
