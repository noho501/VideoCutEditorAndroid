package com.github.noho501.videocuteditor.demo

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.github.noho501.videocuteditor.demo.databinding.ActivityMainBinding
import com.github.noho501.videocuteditor.ui.VideoCutEditorInput
import com.github.noho501.videocuteditor.ui.VideoCutEditorResultContract
import kotlinx.coroutines.launch

/**
 * Demo host screen mirroring iOS VideoCutEditorDemo's MainViewController flow.
 */
class MainActivity : AppCompatActivity(), MainHandlers {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.onVideoPicked(uri)
        }
    }

    private val cutEditorLauncher = registerForActivityResult(
        VideoCutEditorResultContract(this)
    ) { result ->
        val outputFile = result?.outputFile
        if (outputFile != null) {
            viewModel.onExportCompleted(outputFile, result.intro, result.outro)
            startActivity(ResultPlayerActivity.createIntent(this, outputFile))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = DataBindingUtil.setContentView(this, R.layout.activity_main)
        binding.handlers = this
        binding.uiState = viewModel.uiState.value

        applyEdgeToEdgeInsets()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    binding.uiState = state
                    binding.executePendingBindings()
                }
            }
        }
    }

    override fun onSelectVideoClicked() {
        pickVideoLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
        )
    }

    override fun onOpenEditorClicked() {
        val state = viewModel.uiState.value
        val uri = state.selectedVideoUri ?: return
        cutEditorLauncher.launch(
            VideoCutEditorInput(
                videoUri = uri,
                cuts = state.demoCuts,
                introEnabled = state.introEnabled,
                outroEnabled = state.outroEnabled,
            )
        )
    }

    override fun onClearFilesClicked() {
        viewModel.clearTemporaryFiles()
    }

    override fun onIntroEnabledChanged(enabled: Boolean) {
        viewModel.setIntroEnabled(enabled)
    }

    override fun onOutroEnabledChanged(enabled: Boolean) {
        viewModel.setOutroEnabled(enabled)
    }

    private fun applyEdgeToEdgeInsets() {
        val basePadding = (20f * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.demoRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = bars.left + basePadding,
                top = bars.top + basePadding,
                right = bars.right + basePadding,
                bottom = bars.bottom + basePadding,
            )
            insets
        }
    }
}
