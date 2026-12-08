package com.github.noho501.videocuteditor.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.github.noho501.videocuteditor.export.VideoCutExporter
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.GalleryVideoSaver
import com.github.noho501.videocuteditor.storage.MediaStoreGalleryVideoSaver
import com.github.noho501.videocuteditor.validation.VideoCutValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Manages mutable cut list state, selection synchronization, transition settings,
 * and UI state exposed to XML Data Binding.
 */
internal class VideoCutEditorViewModel : ViewModel() {

    sealed interface AddCutResult {
        data class Added(val index: Int, val centerTimeSec: Double) : AddCutResult
        data object VideoTooShort : AddCutResult
    }

    sealed interface ExportOutcome {
        data class Succeeded(val file: File) : ExportOutcome
        data class Failed(val error: Throwable) : ExportOutcome
    }

    sealed interface GallerySaveOutcome {
        data class Saved(val file: File) : GallerySaveOutcome
        data class Failed(val error: Throwable) : GallerySaveOutcome
    }

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _exportOutcome = MutableStateFlow<ExportOutcome?>(null)
    val exportOutcome: StateFlow<ExportOutcome?> = _exportOutcome.asStateFlow()

    private val _gallerySaveOutcome = MutableStateFlow<GallerySaveOutcome?>(null)
    val gallerySaveOutcome: StateFlow<GallerySaveOutcome?> = _gallerySaveOutcome.asStateFlow()

    private val _cuts = mutableListOf<VideoCut>()
    val cuts: List<VideoCut> get() = _cuts.toList()

    var selectedCutIndex: Int? = null
        private set

    var videoDurationSec: Double = 0.0
        private set

    var introEnabled: Boolean = true
        private set

    var outroEnabled: Boolean = true
        private set

    var introConfiguration: VideoBookendConfiguration? = null
        private set

    var outroConfiguration: VideoBookendConfiguration? = null
        private set

    private var initialized = false
    private var bookendsInitialized = false

    private var retainedPlayer: ExoPlayer? = null
    private var retainedVideoUri: Uri? = null
    private var retainedExporter: VideoCutExporter? = null
    private var gallerySaveJob: Job? = null

    var pendingGallerySaveFile: File? = null
    var savedPlaybackPositionMs: Long = 0L
        private set

    fun getOrCreateExporter(context: Context): VideoCutExporter {
        return retainedExporter ?: VideoCutExporter(context.applicationContext).also {
            retainedExporter = it
        }
    }

    fun startExport(
        context: Context,
        sourceUri: Uri,
        outputFile: File,
    ): Boolean {
        if (_uiState.value.isExporting) return false
        _exportOutcome.value = null
        _gallerySaveOutcome.value = null
        pendingGallerySaveFile = null
        setExporting(exporting = true, progress = 0f)

        val exporter = getOrCreateExporter(context)
        exporter.export(
            sourceUri = sourceUri,
            cuts = cuts,
            transitionSettings = _uiState.value.transitionSettings,
            intro = activeIntroConfiguration,
            outro = activeOutroConfiguration,
            outputFile = outputFile,
            onProgress = { progress ->
                setExporting(exporting = true, progress = progress)
            },
            onComplete = { result ->
                setExporting(exporting = false, progress = 0f)
                result.fold(
                    onSuccess = { exportedFile ->
                        _exportOutcome.value = ExportOutcome.Succeeded(exportedFile)
                    },
                    onFailure = { error ->
                        if (error !is CancellationException) {
                            _exportOutcome.value = ExportOutcome.Failed(error)
                        }
                    },
                )
            },
        )
        return true
    }

    fun cancelExport() {
        retainedExporter?.cancel()
        setExporting(exporting = false, progress = 0f)
    }

    fun consumeExportOutcome(): ExportOutcome? {
        val current = _exportOutcome.value
        _exportOutcome.value = null
        return current
    }

    fun saveExportedFileToGallery(
        context: Context,
        exportedFile: File,
    ) {
        saveExportedFileToGallery(
            exportedFile = exportedFile,
            gallerySaver = MediaStoreGalleryVideoSaver(context.applicationContext),
        )
    }

    fun saveExportedFileToGallery(
        exportedFile: File,
        gallerySaver: GalleryVideoSaver,
    ) {
        if (gallerySaveJob?.isActive == true) return
        _gallerySaveOutcome.value = null
        gallerySaveJob = viewModelScope.launch {
            val saveResult = gallerySaver.saveToGallery(exportedFile)
            saveResult.fold(
                onSuccess = {
                    _gallerySaveOutcome.value = GallerySaveOutcome.Saved(exportedFile)
                },
                onFailure = { error ->
                    _gallerySaveOutcome.value = GallerySaveOutcome.Failed(error)
                },
            )
        }
    }

    fun consumeGallerySaveOutcome(): GallerySaveOutcome? {
        val current = _gallerySaveOutcome.value
        _gallerySaveOutcome.value = null
        return current
    }

    fun getOrCreatePlayer(context: Context, videoUri: Uri): ExoPlayer {
        val existing = retainedPlayer
        if (existing != null && retainedVideoUri == videoUri) {
            return existing
        }
        existing?.release()
        val created = ExoPlayer.Builder(context.applicationContext).build().apply {
            setMediaItem(MediaItem.fromUri(videoUri))
            prepare()
        }
        retainedPlayer = created
        retainedVideoUri = videoUri
        return created
    }

    fun releaseHardwareDecoderForBackground() {
        val active = retainedPlayer ?: return
        savedPlaybackPositionMs = active.currentPosition.coerceAtLeast(0L)
        active.pause()
        if (active.playbackState != Player.STATE_IDLE) {
            active.stop()
        }
    }

    fun restorePlayerAfterBackground() {
        val active = retainedPlayer ?: return
        if (active.playbackState == Player.STATE_IDLE) {
            active.prepare()
            if (savedPlaybackPositionMs > 0L) {
                active.seekTo(savedPlaybackPositionMs)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        gallerySaveJob?.cancel()
        gallerySaveJob = null
        retainedExporter?.release()
        retainedExporter = null
        retainedPlayer?.release()
        retainedPlayer = null
        retainedVideoUri = null
    }

    fun initializeBookendsIfNeeded(
        introEnabled: Boolean,
        outroEnabled: Boolean,
        initialIntro: VideoBookendConfiguration?,
        initialOutro: VideoBookendConfiguration?,
    ) {
        if (bookendsInitialized) return
        bookendsInitialized = true
        this.introEnabled = introEnabled
        this.outroEnabled = outroEnabled
        this.introConfiguration = initialIntro?.validated()
        this.outroConfiguration = initialOutro?.validated()
    }

    fun setIntroConfiguration(configuration: VideoBookendConfiguration?) {
        introConfiguration = configuration?.validated()
    }

    fun setOutroConfiguration(configuration: VideoBookendConfiguration?) {
        outroConfiguration = configuration?.validated()
    }

    val activeIntroConfiguration: VideoBookendConfiguration?
        get() = if (introEnabled) introConfiguration else null

    val activeOutroConfiguration: VideoBookendConfiguration?
        get() = if (outroEnabled) outroConfiguration else null

    fun initializeIfNeeded(initialCuts: List<VideoCut>, durationSec: Double) {
        videoDurationSec = durationSec.coerceAtLeast(0.0)
        if (!initialized) {
            initialized = true
            _cuts.clear()
            _cuts.addAll(VideoCutValidator.enforceMinimumDuration(initialCuts, videoDurationSec))
        } else {
            normalizeCuts()
        }
        _uiState.update {
            it.copy(
                cutCount = _cuts.size,
                videoDurationSec = videoDurationSec,
            )
        }
    }

    fun normalizeCuts() {
        val normalized = VideoCutValidator.enforceMinimumDuration(_cuts, videoDurationSec)
        _cuts.clear()
        _cuts.addAll(normalized)
        if (selectedCutIndex != null && selectedCutIndex !in _cuts.indices) {
            selectedCutIndex = null
        }
        _uiState.update { it.copy(cutCount = _cuts.size) }
    }

    fun addCutAt(centerTimeSec: Double): AddCutResult {
        val duration = videoDurationSec
        if (!duration.isFinite() || duration < VideoCut.MINIMUM_EDITING_DURATION_SEC) {
            return AddCutResult.VideoTooShort
        }

        val defaultLength = min(DEFAULT_NEW_CUT_DURATION_SEC, duration)
        val center = centerTimeSec.coerceIn(0.0, duration)
        var start = center - defaultLength / 2.0
        var end = center + defaultLength / 2.0
        if (start < 0.0) {
            end = min(duration, end - start)
            start = 0.0
        }
        if (end > duration) {
            start = max(0.0, start - (end - duration))
            end = duration
        }
        if (end <= start) return AddCutResult.VideoTooShort

        _cuts.add(VideoCut(startTime = start, endTime = end))
        normalizeCuts()
        val addedIndex = _cuts.lastIndex
        selectedCutIndex = addedIndex
        return AddCutResult.Added(index = addedIndex, centerTimeSec = center)
    }

    fun selectCut(index: Int?) {
        selectedCutIndex = index?.takeIf { it in _cuts.indices }
    }

    fun updateSelectedCut(updatedCut: VideoCut): Int? {
        val index = selectedCutIndex ?: return null
        if (index !in _cuts.indices) return null
        _cuts[index] = updatedCut
        return index
    }

    fun deleteCut(index: Int): Boolean {
        if (index !in _cuts.indices) return false
        val previous = selectedCutIndex
        _cuts.removeAt(index)

        // Preserve timeline selection on the same cut after removal.
        if (previous != null) {
            selectedCutIndex = when {
                previous == index -> null
                previous > index -> previous - 1
                else -> previous
            }
        }
        _uiState.update { it.copy(cutCount = _cuts.size) }
        return true
    }

    fun moveCut(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex == toIndex || fromIndex !in _cuts.indices || toIndex !in _cuts.indices) {
            return false
        }
        val previous = selectedCutIndex
        val moved = _cuts.removeAt(fromIndex)
        _cuts.add(toIndex, moved)

        // Keep selection pointing to the same cut after reorder.
        if (previous != null) {
            selectedCutIndex = when {
                previous == fromIndex -> toIndex
                previous in (fromIndex + 1)..toIndex -> previous - 1
                previous in toIndex until fromIndex -> previous + 1
                else -> previous
            }
        }
        return true
    }

    fun setTransition(transition: VideoTransition) {
        _uiState.update { state ->
            state.copy(
                transitionSettings = state.transitionSettings.copy(transition = transition),
            )
        }
    }

    fun setTransitionDuration(durationSec: Double) {
        val clamped = durationSec.coerceIn(
            VideoTransitionSettings.MIN_DURATION_SEC,
            VideoTransitionSettings.MAX_DURATION_SEC,
        )
        _uiState.update { state ->
            state.copy(
                transitionSettings = state.transitionSettings.copy(durationSec = clamped),
            )
        }
    }

    fun updatePlaybackTime(currentTimeSec: Double, isPlaying: Boolean) {
        _uiState.update { state ->
            state.copy(
                currentTimeSec = currentTimeSec.coerceIn(0.0, max(0.0, videoDurationSec)),
                isPlaying = isPlaying,
            )
        }
    }

    fun updateCurrentTimeOnly(currentTimeSec: Double) {
        _uiState.update { state ->
            state.copy(
                currentTimeSec = currentTimeSec.coerceIn(0.0, max(0.0, videoDurationSec)),
            )
        }
    }

    fun updatePlayingOnly(isPlaying: Boolean) {
        _uiState.update { it.copy(isPlaying = isPlaying) }
    }

    fun setPreparingPreview(preparing: Boolean) {
        _uiState.update {
            it.copy(
                isPreparingPreview = preparing,
                exportProgress = if (preparing) 0f else it.exportProgress,
            )
        }
    }

    fun setExporting(exporting: Boolean, progress: Float = 0f) {
        _uiState.update {
            it.copy(
                isExporting = exporting,
                exportProgress = progress.coerceIn(0f, 1f),
            )
        }
    }

    companion object {
        private const val DEFAULT_NEW_CUT_DURATION_SEC = 5.0
    }
}
