package com.github.noho501.videocuteditor.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView
import android.widget.ImageView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.bookend.VideoBookendRenderer
import com.github.noho501.videocuteditor.composition.BookendSlot
import com.github.noho501.videocuteditor.composition.ScheduledClip
import com.github.noho501.videocuteditor.composition.TransitionFrameCalculator
import com.github.noho501.videocuteditor.composition.TransitionFrameState
import com.github.noho501.videocuteditor.composition.TransitionSchedule
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-frame visual state emitted by [TransitionPreviewController] for highlight and bookend views.
 */
internal data class PreviewVisualUpdate(
    val track0State: TransitionFrameState,
    val track1State: TransitionFrameState,
    val bookendAlpha: Float,
    val timelineUs: Long,
    val totalDurationUs: Long,
    val isPlaying: Boolean,
)

/**
 * Drives real-time highlight preview using at most two [ExoPlayer] instances for video cuts
 * (lazily allocating Track 1 only when transitions actually populate it) plus a zero-decoder
 * [BookendRenderSlot] powered by [VideoBookendRenderer] for Intro/Outro clips.
 *
 * Designed to outlive Activity configuration changes via [CutPreviewViewModel] so rotating
 * the device keeps playback running seamlessly without re-buffering.
 */
internal class TransitionPreviewController(
    context: Context,
    private val session: PreviewSession,
) {
    private val appContext = context.applicationContext
    private val schedule: TransitionSchedule = session.schedule
    private val bookendClips: List<ScheduledClip> = schedule.clips.filter { it.isBookend }
    private val track0Clips: List<ScheduledClip> = schedule.clips.filter { !it.isBookend && it.trackIndex == 0 }
    private val track1Clips: List<ScheduledClip> = schedule.clips.filter { !it.isBookend && it.trackIndex == 1 }

    private val track0Slot: TrackSlot?
    private val track1Slot: TrackSlot?
    private val bookendSlot: BookendRenderSlot?
    private val choreographer = Choreographer.getInstance()

    private var onVisualUpdate: ((PreviewVisualUpdate) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    private var timelineUs: Long = 0L
    private var isPlayingRequested: Boolean = false
    private var isReleased: Boolean = false
    private var lastFrameElapsedMs: Long = 0L
    private var isScrubbing: Boolean = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (isReleased) return
            tickFrame()
            if (isPlayingRequested && !isScrubbing) {
                choreographer.postFrameCallback(this)
            }
        }
    }

    init {
        track0Slot = if (track0Clips.isNotEmpty()) {
            TrackSlot(clips = track0Clips, player = createSourceTrackPlayer())
        } else {
            null
        }
        // Only allocate a second hardware video decoder when Track 1 actually has clips (transitions active).
        track1Slot = if (track1Clips.isNotEmpty()) {
            TrackSlot(clips = track1Clips, player = createSourceTrackPlayer())
        } else {
            null
        }
        bookendSlot = if (bookendClips.isNotEmpty()) {
            val rawW = session.metadata.displayWidth.takeIf { it > 0 } ?: 1920
            val rawH = session.metadata.displayHeight.takeIf { it > 0 } ?: 1080
            val scale = min(1.0, 720.0 / max(rawW, rawH).toDouble())
            val renderW = max(2, (rawW * scale).roundToInt())
            val renderH = max(2, (rawH * scale).roundToInt())
            BookendRenderSlot(
                appContext = appContext,
                clips = bookendClips,
                introMedia = session.introBookend,
                outroMedia = session.outroBookend,
                renderWidth = renderW,
                renderHeight = renderH,
            )
        } else {
            null
        }
        seekTo(0L)
    }

    fun attachViews(
        surfaceTrack0: TextureView,
        surfaceTrack1: TextureView,
        bookendImageView: ImageView,
        onVisualUpdate: (PreviewVisualUpdate) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (isReleased) return
        this.onVisualUpdate = onVisualUpdate
        this.onError = onError
        track0Slot?.player?.setVideoTextureView(surfaceTrack0)
        track1Slot?.player?.setVideoTextureView(surfaceTrack1)
        bookendSlot?.attachImageView(bookendImageView)
        bookendSlot?.renderCurrentFrame(timelineUs)
        emitVisualUpdate()
    }

    fun detachViews() {
        onVisualUpdate = null
        onError = null
        track0Slot?.player?.clearVideoSurface()
        track1Slot?.player?.clearVideoSurface()
        bookendSlot?.detachImageView()
    }

    fun play() {
        if (isReleased) return
        if (timelineUs >= schedule.totalDurationUs && schedule.totalDurationUs > 0L) {
            seekTo(0L)
        }
        isPlayingRequested = true
        lastFrameElapsedMs = SystemClock.elapsedRealtime()
        syncPlaybackState(timelineUs, shouldPlay = true)
        choreographer.removeFrameCallback(frameCallback)
        choreographer.postFrameCallback(frameCallback)
        emitVisualUpdate()
    }

    fun pause() {
        if (isReleased) return
        isPlayingRequested = false
        choreographer.removeFrameCallback(frameCallback)
        track0Slot?.pause()
        track1Slot?.pause()
        bookendSlot?.pause()
        emitVisualUpdate()
    }

    fun togglePlayPause() {
        if (isPlayingRequested) pause() else play()
    }

    fun beginScrub() {
        isScrubbing = true
        choreographer.removeFrameCallback(frameCallback)
        track0Slot?.pause()
        track1Slot?.pause()
        bookendSlot?.pause()
    }

    fun scrubTo(targetTimelineUs: Long) {
        seekTo(targetTimelineUs)
    }

    fun endScrub() {
        isScrubbing = false
        if (isPlayingRequested) {
            lastFrameElapsedMs = SystemClock.elapsedRealtime()
            syncPlaybackState(timelineUs, shouldPlay = true)
            choreographer.postFrameCallback(frameCallback)
        }
        emitVisualUpdate()
    }

    fun seekTo(targetTimelineUs: Long) {
        if (isReleased) return
        timelineUs = targetTimelineUs.coerceIn(0L, schedule.totalDurationUs.coerceAtLeast(0L))
        lastFrameElapsedMs = SystemClock.elapsedRealtime()
        track0Slot?.seekForTimeline(timelineUs)
        track1Slot?.seekForTimeline(timelineUs)
        bookendSlot?.seekForTimeline(timelineUs)
        if (isPlayingRequested && !isScrubbing) {
            syncPlaybackState(timelineUs, shouldPlay = true)
        }
        emitVisualUpdate()
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        isPlayingRequested = false
        choreographer.removeFrameCallback(frameCallback)
        detachViews()
        track0Slot?.release()
        track1Slot?.release()
        bookendSlot?.release()
    }

    private fun createSourceTrackPlayer(): ExoPlayer {
        return ExoPlayer.Builder(appContext).build().apply {
            setMediaItem(MediaItem.fromUri(session.sourceUri))
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val message = error.cause?.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: error.localizedMessage
                        ?: appContext.getString(R.string.vce_alert_preview_error_fallback)
                    pause()
                    onError?.invoke(message)
                }
            })
            prepare()
        }
    }

    private fun tickFrame() {
        val nowMs = SystemClock.elapsedRealtime()
        val deltaUs = ((nowMs - lastFrameElapsedMs).coerceIn(0L, MAX_FRAME_DELTA_MS)) * 1_000L
        lastFrameElapsedMs = nowMs

        val activeBookend = bookendSlot?.hasActiveClip(timelineUs) == true
        val activeCutSlots = listOfNotNull(track0Slot, track1Slot).filter { it.hasActiveClip(timelineUs) }
        val allActiveReady = if (activeBookend) {
            true
        } else {
            activeCutSlots.all { it.isReadyForPlayback() }
        }

        if (allActiveReady) {
            val primaryClockUs = if (activeBookend) null else deriveTimelineFromActivePlayer(activeCutSlots)
            val wallNextUs = timelineUs + deltaUs
            timelineUs = when {
                primaryClockUs != null && primaryClockUs > timelineUs -> primaryClockUs
                primaryClockUs != null && wallNextUs - primaryClockUs <= CLOCK_JITTER_US -> wallNextUs
                else -> wallNextUs
            }.coerceAtMost(schedule.totalDurationUs)
        }

        if (timelineUs >= schedule.totalDurationUs) {
            timelineUs = schedule.totalDurationUs
            isPlayingRequested = false
            track0Slot?.pause()
            track1Slot?.pause()
            bookendSlot?.pause()
            emitVisualUpdate()
            return
        }

        syncPlaybackState(timelineUs, shouldPlay = isPlayingRequested)
        emitVisualUpdate()
    }

    private fun deriveTimelineFromActivePlayer(activeSlots: List<TrackSlot>): Long? {
        val driver = activeSlots.maxByOrNull { it.activeClip?.index ?: -1 } ?: return null
        val clip = driver.activeClip ?: return null
        if (!driver.player.isPlaying) return null
        val sourcePosUs = driver.player.currentPosition * 1_000L
        if (sourcePosUs < clip.sourceStartUs - CLOCK_JITTER_US) return null
        val localUs = (sourcePosUs - clip.sourceStartUs).coerceIn(0L, clip.durationUs)
        return clip.timelineStartUs + localUs
    }

    private fun syncPlaybackState(nowUs: Long, shouldPlay: Boolean) {
        track0Slot?.update(nowUs, shouldPlay)
        track1Slot?.update(nowUs, shouldPlay)
        bookendSlot?.update(nowUs, shouldPlay)
    }

    private fun emitVisualUpdate() {
        val isBookendActive = bookendClips.any { timelineUs >= it.timelineStartUs && timelineUs < it.timelineEndUs }
        val track0State = if (isBookendActive) {
            TransitionFrameState(alpha = 0f)
        } else {
            TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, timelineUs)
        }
        val track1State = if (isBookendActive) {
            TransitionFrameState(alpha = 0f)
        } else {
            TransitionFrameCalculator.evaluate(schedule, trackIndex = 1, timelineUs)
        }
        onVisualUpdate?.invoke(
            PreviewVisualUpdate(
                track0State = track0State,
                track1State = track1State,
                bookendAlpha = if (isBookendActive) 1f else 0f,
                timelineUs = timelineUs,
                totalDurationUs = schedule.totalDurationUs,
                isPlaying = isPlayingRequested,
            )
        )
    }

    private class TrackSlot(
        private val clips: List<ScheduledClip>,
        val player: ExoPlayer,
    ) {
        var activeClip: ScheduledClip? = null
            private set

        private var preparedClipIndex: Int = -1

        fun hasActiveClip(nowUs: Long): Boolean = findActiveClip(nowUs) != null

        fun isReadyForPlayback(): Boolean {
            val state = player.playbackState
            return state == Player.STATE_READY || state == Player.STATE_ENDED
        }

        fun seekForTimeline(nowUs: Long) {
            val active = findActiveClip(nowUs)
            if (active != null) {
                activeClip = active
                preparedClipIndex = active.index
                val targetSourceUs = active.sourceStartUs + (nowUs - active.timelineStartUs)
                player.seekTo((targetSourceUs / 1_000L).coerceAtLeast(0L))
                applyAudioGain(active, nowUs)
            } else {
                activeClip = null
                player.pause()
                player.volume = 0f
                prewarmNextClip(nowUs)
            }
        }

        fun update(nowUs: Long, shouldPlay: Boolean) {
            val active = findActiveClip(nowUs)
            if (active != null) {
                if (preparedClipIndex != active.index) {
                    preparedClipIndex = active.index
                    val targetSourceUs = active.sourceStartUs + (nowUs - active.timelineStartUs)
                    player.seekTo((targetSourceUs / 1_000L).coerceAtLeast(0L))
                }
                activeClip = active
                applyAudioGain(active, nowUs)
                if (shouldPlay && !player.playWhenReady) {
                    player.playWhenReady = true
                } else if (!shouldPlay && player.playWhenReady) {
                    player.playWhenReady = false
                }
            } else {
                activeClip = null
                if (player.playWhenReady) {
                    player.playWhenReady = false
                }
                player.volume = 0f
                prewarmNextClip(nowUs)
            }
        }

        fun pause() {
            player.playWhenReady = false
        }

        fun release() {
            player.clearVideoSurface()
            player.release()
        }

        private fun findActiveClip(nowUs: Long): ScheduledClip? =
            clips.firstOrNull { nowUs >= it.timelineStartUs && nowUs < it.timelineEndUs }

        private fun prewarmNextClip(nowUs: Long) {
            val next = clips.firstOrNull { it.timelineStartUs >= nowUs } ?: return
            if (preparedClipIndex == next.index) return
            preparedClipIndex = next.index
            player.playWhenReady = false
            player.seekTo((next.sourceStartUs / 1_000L).coerceAtLeast(0L))
        }

        private fun applyAudioGain(clip: ScheduledClip, nowUs: Long) {
            val localUs = (nowUs - clip.timelineStartUs).coerceIn(0L, clip.durationUs)
            var gain = 1f
            if (clip.incomingOverlapUs > 0L && localUs < clip.incomingOverlapUs) {
                gain *= (localUs.toFloat() / clip.incomingOverlapUs.toFloat()).coerceIn(0f, 1f)
            }
            val outgoingStartUs = clip.durationUs - clip.outgoingOverlapUs
            if (clip.outgoingOverlapUs > 0L && localUs > outgoingStartUs) {
                val remainingUs = (clip.durationUs - localUs).coerceAtLeast(0L)
                gain *= (remainingUs.toFloat() / clip.outgoingOverlapUs.toFloat()).coerceAtLeast(0f)
            }
            player.volume = gain.coerceIn(0f, 1f)
        }
    }

    /**
     * Renders Intro/Outro frames directly using [VideoBookendRenderer] (zero hardware video decoders)
     * and plays optional custom bookend audio via an audio-only [ExoPlayer].
     */
    private class BookendRenderSlot(
        appContext: Context,
        private val clips: List<ScheduledClip>,
        private val introMedia: PreviewBookendMedia?,
        private val outroMedia: PreviewBookendMedia?,
        renderWidth: Int,
        renderHeight: Int,
    ) {
        private val introRenderer: VideoBookendRenderer? =
            introMedia?.let { VideoBookendRenderer(it.configuration, renderWidth, renderHeight) }
        private val outroRenderer: VideoBookendRenderer? =
            outroMedia?.let { VideoBookendRenderer(it.configuration, renderWidth, renderHeight) }

        private val hasAnyAudio = introMedia?.audioFile != null || outroMedia?.audioFile != null
        private val audioPlayer: ExoPlayer? = if (hasAnyAudio) ExoPlayer.Builder(appContext).build() else null

        private var imageView: ImageView? = null
        private var frameBuffer: Bitmap = Bitmap.createBitmap(renderWidth, renderHeight, Bitmap.Config.ARGB_8888)
        private var activeClipIndex: Int = -1
        private var loadedAudioPath: String? = null
        private var lastRenderedFrameTimeMs: Long = -1L

        fun attachImageView(view: ImageView) {
            imageView = view
            view.setImageBitmap(frameBuffer)
        }

        fun detachImageView() {
            imageView?.setImageDrawable(null)
            imageView = null
        }

        fun hasActiveClip(nowUs: Long): Boolean = findActiveClip(nowUs) != null

        fun renderCurrentFrame(nowUs: Long) {
            val active = findActiveClip(nowUs) ?: return
            val renderer = rendererFor(active.bookendSlot) ?: return
            val localSec = ((nowUs - active.timelineStartUs).coerceIn(0L, active.durationUs)) / 1_000_000.0
            renderer.renderBitmap(localSec, frameBuffer)
            imageView?.setImageBitmap(frameBuffer)
            imageView?.invalidate()
        }

        fun seekForTimeline(nowUs: Long) {
            val active = findActiveClip(nowUs)
            if (active != null) {
                activeClipIndex = active.index
                lastRenderedFrameTimeMs = -1L
                renderCurrentFrame(nowUs)
                val media = mediaFor(active.bookendSlot)
                val localUs = (nowUs - active.timelineStartUs).coerceIn(0L, active.durationUs)
                if (media != null) {
                    syncAudio(media, active.durationUs, localUs, shouldPlay = false, seek = true)
                }
            } else {
                activeClipIndex = -1
                audioPlayer?.playWhenReady = false
            }
        }

        fun update(nowUs: Long, shouldPlay: Boolean) {
            val active = findActiveClip(nowUs)
            if (active != null) {
                val switching = activeClipIndex != active.index
                activeClipIndex = active.index
                val localUs = (nowUs - active.timelineStartUs).coerceIn(0L, active.durationUs)
                val frameBucketMs = localUs / 33_000L
                if (switching || frameBucketMs != lastRenderedFrameTimeMs) {
                    lastRenderedFrameTimeMs = frameBucketMs
                    renderCurrentFrame(nowUs)
                }
                val media = mediaFor(active.bookendSlot)
                if (media != null) {
                    syncAudio(media, active.durationUs, localUs, shouldPlay = shouldPlay, seek = switching)
                }
            } else {
                activeClipIndex = -1
                if (audioPlayer?.playWhenReady == true) {
                    audioPlayer.playWhenReady = false
                }
            }
        }

        fun pause() {
            audioPlayer?.playWhenReady = false
        }

        fun release() {
            detachImageView()
            introRenderer?.release()
            outroRenderer?.release()
            audioPlayer?.release()
            if (!frameBuffer.isRecycled) frameBuffer.recycle()
        }

        private fun findActiveClip(nowUs: Long): ScheduledClip? =
            clips.firstOrNull { nowUs >= it.timelineStartUs && nowUs < it.timelineEndUs }

        private fun rendererFor(slot: BookendSlot): VideoBookendRenderer? = when (slot) {
            BookendSlot.INTRO -> introRenderer
            BookendSlot.OUTRO -> outroRenderer
            BookendSlot.NONE -> null
        }

        private fun mediaFor(slot: BookendSlot): PreviewBookendMedia? = when (slot) {
            BookendSlot.INTRO -> introMedia
            BookendSlot.OUTRO -> outroMedia
            BookendSlot.NONE -> null
        }

        private fun syncAudio(
            media: PreviewBookendMedia,
            slotDurationUs: Long,
            localUs: Long,
            shouldPlay: Boolean,
            seek: Boolean,
        ) {
            val player = audioPlayer ?: return
            val audioFile = media.audioFile
            if (audioFile == null || !audioFile.exists() || media.audioDurationUs <= 0L) {
                player.playWhenReady = false
                return
            }
            val path = audioFile.absolutePath
            var justLoaded = false
            if (loadedAudioPath != path) {
                loadedAudioPath = path
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(audioFile)))
                player.prepare()
                justLoaded = true
            }
            val effectiveDurationUs = min(media.audioDurationUs, slotDurationUs).coerceAtLeast(1L)
            if (localUs >= effectiveDurationUs) {
                player.playWhenReady = false
                player.volume = 0f
                return
            }
            if (seek || justLoaded) {
                player.seekTo((localUs / 1_000L).coerceAtLeast(0L))
            }
            val cfg = media.configuration.validated()
            val tSec = localUs / 1_000_000.0
            val durSec = effectiveDurationUs / 1_000_000.0
            val fadeInSec = cfg.audioFadeIn.coerceIn(0.0, durSec / 2.0)
            val fadeOutSec = cfg.audioFadeOut.coerceIn(0.0, durSec / 2.0)
            val fadeIn = if (fadeInSec > 0.0) (tSec / fadeInSec).coerceIn(0.0, 1.0) else 1.0
            val fadeOut = if (fadeOutSec > 0.0) ((durSec - tSec) / fadeOutSec).coerceIn(0.0, 1.0) else 1.0
            player.volume = (cfg.audioVolume * min(fadeIn, fadeOut)).toFloat().coerceIn(0f, 1f)
            player.playWhenReady = shouldPlay
        }
    }

    companion object {
        private const val MAX_FRAME_DELTA_MS = 100L
        private const val CLOCK_JITTER_US = 80_000L
    }
}
