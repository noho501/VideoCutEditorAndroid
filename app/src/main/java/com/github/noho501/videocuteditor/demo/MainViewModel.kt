package com.github.noho501.videocuteditor.demo

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.storage.AndroidVideoMetadataReader
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.ui.bookend.BookendLabels
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Loads the bundled sample video, handles picked video copies, and reports localized demo status.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val metadataReader = AndroidVideoMetadataReader(appContext)

    private val _uiState = MutableStateFlow(
        MainUiState(statusText = appContext.getString(R.string.demo_no_video_selected))
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        loadBundledSampleVideo()
    }

    fun onVideoPicked(sourceUri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val tempFile = File(
                        appContext.cacheDir,
                        "demo-selected-video-${UUID.randomUUID()}.mp4",
                    )
                    appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                        tempFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: error(appContext.getString(R.string.demo_error_open_video))

                    val uri = Uri.fromFile(tempFile)
                    val metadata = metadataReader.read(uri)
                    require(metadata.durationSec.isFinite() && metadata.durationSec > 0.0) {
                        appContext.getString(R.string.demo_error_read_video)
                    }
                    uri to tempFile.name
                }
            }

            result.fold(
                onSuccess = { (uri, fileName) ->
                    _uiState.update {
                        it.copy(
                            selectedVideoUri = uri,
                            demoCuts = emptyList(),
                            statusText = appContext.getString(R.string.demo_status_selected_video, fileName),
                        )
                    }
                },
                onFailure = { error ->
                    val detail = error.localizedMessage ?: appContext.getString(R.string.demo_error_unknown)
                    _uiState.update {
                        it.copy(
                            statusText = appContext.getString(R.string.demo_error_copy_video, detail),
                        )
                    }
                },
            )
        }
    }

    fun setIntroEnabled(enabled: Boolean) {
        _uiState.update { it.copy(introEnabled = enabled) }
    }

    fun setOutroEnabled(enabled: Boolean) {
        _uiState.update { it.copy(outroEnabled = enabled) }
    }

    fun onExportCompleted(
        outputFile: File,
        intro: VideoBookendConfiguration? = null,
        outro: VideoBookendConfiguration? = null,
    ) {
        val noneLabel = appContext.getString(R.string.demo_common_none)
        val introText = intro?.let {
            appContext.getString(
                R.string.demo_bookend_summary_format,
                BookendLabels.label(appContext, it.template),
                VideoCutFormatting.durationSeconds(it.duration),
            )
        } ?: noneLabel
        val outroText = outro?.let {
            appContext.getString(
                R.string.demo_bookend_summary_format,
                BookendLabels.label(appContext, it.template),
                VideoCutFormatting.durationSeconds(it.duration),
            )
        } ?: noneLabel
        _uiState.update {
            it.copy(
                statusText = appContext.getString(
                    R.string.demo_status_exported,
                    outputFile.name,
                    introText,
                    outroText,
                )
            )
        }
    }

    fun clearTemporaryFiles() {
        VideoCutFileManager.clearTemporaryFiles(appContext).fold(
            onSuccess = {
                _uiState.update {
                    it.copy(statusText = appContext.getString(R.string.demo_files_cleared))
                }
            },
            onFailure = { error ->
                val detail = error.localizedMessage ?: appContext.getString(R.string.demo_error_unknown)
                _uiState.update {
                    it.copy(
                        statusText = appContext.getString(R.string.demo_error_cleanup_failed, detail)
                    )
                }
            },
        )
    }

    private fun loadBundledSampleVideo() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val cachedSample = File(appContext.cacheDir, BUNDLED_SAMPLE_NAME)
                    if (!cachedSample.exists() || cachedSample.length() == 0L) {
                        appContext.assets.open(BUNDLED_SAMPLE_NAME).use { input ->
                            cachedSample.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    val uri = Uri.fromFile(cachedSample)
                    val metadata = metadataReader.read(uri)
                    require(metadata.durationSec.isFinite() && metadata.durationSec > 0.0) {
                        appContext.getString(R.string.demo_error_invalid_sample_duration)
                    }
                    uri
                }
            }

            result.fold(
                onSuccess = { uri ->
                    _uiState.update {
                        it.copy(
                            selectedVideoUri = uri,
                            demoCuts = emptyList(),
                            statusText = appContext.getString(
                                R.string.demo_status_default_video,
                                BUNDLED_SAMPLE_NAME,
                            ),
                        )
                    }
                },
                onFailure = { error ->
                    val detail = error.localizedMessage ?: appContext.getString(R.string.demo_error_unknown)
                    _uiState.update {
                        it.copy(
                            statusText = appContext.getString(
                                R.string.demo_error_read_sample_video,
                                BUNDLED_SAMPLE_NAME,
                                detail,
                            ),
                        )
                    }
                },
            )
        }
    }

    companion object {
        private const val BUNDLED_SAMPLE_NAME = "test-video.MP4"
    }
}
