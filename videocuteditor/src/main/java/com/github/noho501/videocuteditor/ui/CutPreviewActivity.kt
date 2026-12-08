package com.github.noho501.videocuteditor.ui

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModel
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.composition.TransitionFrameState
import com.github.noho501.videocuteditor.databinding.ActivityCutPreviewBinding
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import kotlin.math.roundToInt

/**
 * Immutable UI state bound to `activity_cut_preview.xml` via Data Binding.
 */
data class CutPreviewUiState(
    val isPlaying: Boolean = false,
    val currentTimeText: String = "00:00",
    val totalTimeText: String = "00:00",
    val progressScaled: Int = 0,
)

/**
 * Retains [TransitionPreviewController] across configuration changes so rotating the screen
 * keeps full-screen preview playback running continuously without pausing or re-buffering.
 */
internal class CutPreviewViewModel : ViewModel() {
    var controller: TransitionPreviewController? = null
    var startedInitialPlayback: Boolean = false

    fun getOrCreateController(
        context: Context,
        session: PreviewSession,
    ): TransitionPreviewController {
        controller?.let { return it }
        return TransitionPreviewController(context, session).also { controller = it }
    }

    override fun onCleared() {
        controller?.release()
        controller = null
    }
}

/**
 * Full-screen real-time composition preview player rendering all 7 transitions, Intro/Outro
 * title animations, and audio envelopes without an intermediate render-to-file export step.
 */
class CutPreviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCutPreviewBinding
    private val viewModel: CutPreviewViewModel by viewModels()
    private var controller: TransitionPreviewController? = null
    private var totalDurationUs: Long = 0L
    private var isUserScrubbing: Boolean = false
    private var errorDialogShown: Boolean = false
    private val wipeClipRect = Rect()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = DataBindingUtil.setContentView(this, R.layout.activity_cut_preview)
        binding.uiState = CutPreviewUiState()
        binding.onClose = View.OnClickListener { finish() }
        binding.onTogglePlayPause = View.OnClickListener { controller?.togglePlayPause() }

        applyEdgeToEdgeInsets()

        val token = intent.getStringExtra(EXTRA_PREVIEW_TOKEN)
        val session = token?.let { PreviewCompositionCache.find(it) }
        if (session == null) {
            showPreviewError(getString(R.string.vce_alert_preview_error_fallback))
            return
        }

        totalDurationUs = session.schedule.totalDurationUs.coerceAtLeast(1L)
        // Non-opaque TextureViews are required for clean GPU alpha blending across overlapping tracks.
        binding.surfaceTrack0.isOpaque = false
        binding.surfaceTrack1.isOpaque = false
        applyStageAspectRatio(session.metadata.displayWidth, session.metadata.displayHeight)
        setupSeekBar()

        val activeController = viewModel.getOrCreateController(this, session)
        controller = activeController
        activeController.attachViews(
            surfaceTrack0 = binding.surfaceTrack0,
            surfaceTrack1 = binding.surfaceTrack1,
            bookendImageView = binding.bookendPreviewImage,
            onVisualUpdate = { update -> renderFrameUpdate(update) },
            onError = { message -> showPreviewError(message) },
        )
        if (!viewModel.startedInitialPlayback) {
            viewModel.startedInitialPlayback = true
            activeController.play()
        }
    }

    override fun onPause() {
        super.onPause()
        // Keep playing seamlessly across device rotation; pause only when leaving the screen.
        if (!isChangingConfigurations) {
            controller?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        controller?.detachViews()
        controller = null
    }

    private fun applyStageAspectRatio(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val lp = binding.previewStage.layoutParams as? ConstraintLayout.LayoutParams ?: return
        lp.dimensionRatio = "$width:$height"
        binding.previewStage.layoutParams = lp
    }

    private fun setupSeekBar() {
        binding.previewSeekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isUserScrubbing = true
                    controller?.beginScrub()
                }

                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val targetUs = ((progress / 1000.0) * totalDurationUs).toLong()
                    controller?.scrubTo(targetUs)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isUserScrubbing = false
                    controller?.endScrub()
                }
            }
        )
    }

    private fun renderFrameUpdate(update: PreviewVisualUpdate) {
        val stageWidth = binding.previewStage.width.toFloat()
        val stageHeight = binding.previewStage.height
        applySurfaceState(binding.surfaceTrack0, update.track0State, stageWidth, stageHeight)
        applySurfaceState(binding.surfaceTrack1, update.track1State, stageWidth, stageHeight)
        binding.bookendPreviewImage.alpha = update.bookendAlpha.coerceIn(0f, 1f)

        val progress = if (update.totalDurationUs > 0L) {
            ((update.timelineUs.toDouble() / update.totalDurationUs.toDouble()) * 1000.0)
                .roundToInt()
                .coerceIn(0, 1000)
        } else {
            0
        }

        binding.uiState = CutPreviewUiState(
            isPlaying = update.isPlaying,
            currentTimeText = VideoCutFormatting.shortTime(update.timelineUs / 1_000_000.0),
            totalTimeText = VideoCutFormatting.shortTime(update.totalDurationUs / 1_000_000.0),
            progressScaled = if (isUserScrubbing) binding.previewSeekBar.progress else progress,
        )
        binding.executePendingBindings()
    }

    private fun applySurfaceState(
        surface: TextureView,
        state: TransitionFrameState,
        stageWidth: Float,
        stageHeight: Int,
    ) {
        surface.alpha = state.alpha.coerceIn(0f, 1f)
        surface.scaleX = state.scale
        surface.scaleY = state.scale
        surface.translationX = state.translationXFraction * stageWidth

        val hasWipeCrop = state.wipeMinX > 0f || state.wipeMaxX < 1f
        if (hasWipeCrop && stageWidth > 0f && stageHeight > 0) {
            wipeClipRect.set(
                (state.wipeMinX * stageWidth).roundToInt().coerceIn(0, stageWidth.roundToInt()),
                0,
                (state.wipeMaxX * stageWidth).roundToInt().coerceIn(0, stageWidth.roundToInt()),
                stageHeight,
            )
            surface.clipBounds = wipeClipRect
        } else if (surface.clipBounds != null) {
            surface.clipBounds = null
        }
    }

    private fun applyEdgeToEdgeInsets() {
        val baseMargin = (16f * resources.displayMetrics.density).roundToInt()
        val baseVerticalPad = (12f * resources.displayMetrics.density).roundToInt()
        val baseHorizontalPad = (16f * resources.displayMetrics.density).roundToInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.previewRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.closePreviewButton.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = bars.top + baseMargin
                marginStart = bars.left + baseMargin
            }
            binding.previewControlsBar.updatePadding(
                left = bars.left + baseHorizontalPad,
                top = baseVerticalPad,
                right = bars.right + baseHorizontalPad,
                bottom = bars.bottom + baseVerticalPad,
            )
            insets
        }
    }

    private fun showPreviewError(message: String) {
        if (errorDialogShown || isFinishing || isDestroyed) return
        errorDialogShown = true
        AlertDialog.Builder(this)
            .setTitle(R.string.vce_alert_preview_error_title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(R.string.vce_action_close) { _, _ -> finish() }
            .show()
    }

    companion object {
        private const val EXTRA_PREVIEW_TOKEN = "extra_preview_token"

        internal fun createIntent(context: Context, token: String): Intent =
            Intent(context, CutPreviewActivity::class.java).apply {
                putExtra(EXTRA_PREVIEW_TOKEN, token)
            }
    }
}
