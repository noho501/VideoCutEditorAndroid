package com.github.noho501.videocuteditor.demo

import android.net.Uri
import com.github.noho501.videocuteditor.model.VideoCut

data class MainUiState(
    val selectedVideoUri: Uri? = null,
    val demoCuts: List<VideoCut> = emptyList(),
    val introEnabled: Boolean = true,
    val outroEnabled: Boolean = true,
    val statusText: String = "",
) {
    val canOpenEditor: Boolean
        get() = selectedVideoUri != null
}

interface MainHandlers {
    fun onSelectVideoClicked()
    fun onOpenEditorClicked()
    fun onClearFilesClicked()
    fun onIntroEnabledChanged(enabled: Boolean)
    fun onOutroEnabledChanged(enabled: Boolean)
}
