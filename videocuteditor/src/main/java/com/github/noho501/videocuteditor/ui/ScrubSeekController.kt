package com.github.noho501.videocuteditor.ui

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import kotlin.math.roundToLong

/**
 * Serializes rapid scrub seeks so only one decoder seek runs in flight at a time,
 * followed by an exact seek once scrubbing finishes.
 */
@OptIn(UnstableApi::class)
internal class ScrubSeekController(private val player: ExoPlayer) {

    private var pendingTimeMs: Long? = null
    private var seekInFlight: Boolean = false
    private var generation: Int = 0

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && seekInFlight) {
                seekInFlight = false
                performNextScrubSeek()
            }
        }
    }

    init {
        player.addListener(listener)
    }

    fun requestScrubSeek(timeSec: Double) {
        pendingTimeMs = toMillis(timeSec)
        if (!seekInFlight) {
            performNextScrubSeek()
        }
    }

    fun finishScrubSeek(timeSec: Double) {
        generation++
        pendingTimeMs = null
        seekInFlight = false
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo(toMillis(timeSec))
    }

    fun cancelPendingSeeks() {
        generation++
        pendingTimeMs = null
        seekInFlight = false
    }

    fun release() {
        cancelPendingSeeks()
        player.removeListener(listener)
    }

    private fun performNextScrubSeek() {
        val targetMs = pendingTimeMs ?: run {
            seekInFlight = false
            return
        }
        pendingTimeMs = null
        seekInFlight = true
        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        player.seekTo(targetMs)
    }

    private fun toMillis(seconds: Double): Long =
        (seconds.coerceAtLeast(0.0) * 1000.0).roundToLong()
}
