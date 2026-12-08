package com.github.noho501.videocuteditor.ui.bookend

import android.media.MediaPlayer
import androidx.lifecycle.ViewModel
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import java.io.File

/**
 * Preserves the editable Intro/Outro draft, playback toggle states, synchronized audio player,
 * and expanded disclosure sections across Android configuration changes (e.g., screen rotation).
 */
internal class VideoBookendEditorViewModel : ViewModel() {

    var initialized: Boolean = false
        private set

    var isIntro: Boolean = true
        private set

    var draft: VideoBookendConfiguration = VideoBookendConfiguration()

    var isPlaying: Boolean = true
    var isLooping: Boolean = true
    var currentTimeSec: Double = 0.0

    var logoFileName: String? = null
    var audioFileName: String? = null

    val expandedSections: MutableSet<String> = mutableSetOf()

    var retainedAudioPlayer: MediaPlayer? = null
    var retainedAudioFile: File? = null
    var retainedAudioHash: Int = 0

    fun initializeIfNeeded(
        initialConfig: VideoBookendConfiguration?,
        isIntro: Boolean,
        defaultTitle: String,
        defaultSubtitle: String,
    ) {
        if (initialized) return
        initialized = true
        this.isIntro = isIntro
        draft = if (initialConfig != null) {
            initialConfig.validated()
        } else {
            VideoBookendConfiguration().let { base ->
                base.copy(
                    title = base.title.copy(text = defaultTitle),
                    subtitle = base.subtitle.copy(text = defaultSubtitle),
                )
            }
        }
    }

    fun updateDraft(transform: (VideoBookendConfiguration) -> VideoBookendConfiguration) {
        draft = transform(draft)
    }

    fun stepDuration(deltaSec: Double): Double {
        val next = (draft.duration + deltaSec).coerceIn(
            VideoBookendConfiguration.MIN_DURATION_SEC,
            VideoBookendConfiguration.MAX_DURATION_SEC,
        )
        // Round to nearest 0.5s to avoid floating-point drift.
        val snapped = Math.round(next * 2.0) / 2.0
        draft = draft.copy(duration = snapped)
        return snapped
    }

    fun validatedDraft(): VideoBookendConfiguration = draft.validated()

    fun releaseRetainedAudio() {
        runCatching { retainedAudioPlayer?.stop() }
        runCatching { retainedAudioPlayer?.release() }
        retainedAudioPlayer = null
        retainedAudioFile?.let { runCatching { it.delete() } }
        retainedAudioFile = null
        retainedAudioHash = 0
    }

    override fun onCleared() {
        super.onCleared()
        releaseRetainedAudio()
    }
}
