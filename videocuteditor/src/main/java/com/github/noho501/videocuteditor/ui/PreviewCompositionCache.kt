package com.github.noho501.videocuteditor.ui

import android.net.Uri
import com.github.noho501.videocuteditor.composition.TransitionSchedule
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.VideoMetadata
import java.io.File
import java.util.UUID

/**
 * Lightweight preview payload for a single Intro or Outro rendered directly via [VideoBookendRenderer]
 * without consuming a hardware video decoder.
 */
internal data class PreviewBookendMedia(
    val configuration: VideoBookendConfiguration,
    val audioFile: File? = null,
    val audioDurationUs: Long = 0L,
)

/**
 * Lightweight preview payload shared between [VideoCutEditorActivity] and [CutPreviewActivity].
 */
internal data class PreviewSession(
    val sourceUri: Uri,
    val cuts: List<VideoCut>,
    val settings: VideoTransitionSettings,
    val metadata: VideoMetadata,
    val schedule: TransitionSchedule,
    val introBookend: PreviewBookendMedia? = null,
    val outroBookend: PreviewBookendMedia? = null,
)

/**
 * In-memory cache bridging [VideoCutEditorActivity] and [CutPreviewActivity] so repeated
 * previews reuse the same [PreviewSession] instantaneously.
 */
internal object PreviewCompositionCache {

    data class Key(
        val cuts: List<VideoCut>,
        val settings: VideoTransitionSettings,
        val intro: VideoBookendConfiguration? = null,
        val outro: VideoBookendConfiguration? = null,
    )

    private var cachedKey: Key? = null
    private var cachedToken: String? = null
    private var cachedSession: PreviewSession? = null

    @Synchronized
    fun getIfMatches(key: Key): String? {
        return if (cachedKey == key && cachedSession != null) cachedToken else null
    }

    @Synchronized
    fun put(key: Key, session: PreviewSession): String {
        val token = UUID.randomUUID().toString()
        cachedKey = key
        cachedToken = token
        cachedSession = session
        return token
    }

    @Synchronized
    fun find(token: String): PreviewSession? {
        return if (cachedToken == token) cachedSession else null
    }

    @Synchronized
    fun clear() {
        cachedKey = null
        cachedToken = null
        cachedSession = null
    }
}
