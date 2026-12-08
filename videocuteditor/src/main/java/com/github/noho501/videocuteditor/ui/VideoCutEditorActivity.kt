package com.github.noho501.videocuteditor.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.bookend.VideoBookendRenderer
import com.github.noho501.videocuteditor.bookend.VideoBookendSession
import com.github.noho501.videocuteditor.composition.TransitionScheduleCalculator
import com.github.noho501.videocuteditor.databinding.ActivityVideoCutEditorBinding
import com.github.noho501.videocuteditor.export.VideoCutExporter
import com.github.noho501.videocuteditor.export.VideoMerger
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.AndroidVideoMetadataReader
import com.github.noho501.videocuteditor.storage.BookendTransferStore
import com.github.noho501.videocuteditor.storage.VideoBookendPreferences
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.storage.VideoMetadata
import com.github.noho501.videocuteditor.timeline.VideoTimelineView
import com.github.noho501.videocuteditor.ui.bookend.BookendLabels
import com.github.noho501.videocuteditor.ui.bookend.VideoBookendEditorActivity
import com.github.noho501.videocuteditor.validation.VideoCutValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Full-featured video highlight cut editor with interactive thumbnail timeline,
 * inline handle trimming, 7 visual transitions with audio crossfade, fast preview,
 * drag-to-reorder & swipe-to-delete list, single-pass MP4 export, and Gallery saving.
 */
@OptIn(UnstableApi::class)
class VideoCutEditorActivity : AppCompatActivity(), VideoCutEditorHandlers {

    private enum class InteractionMode {
        IDLE,
        PLAYING,
        USER_SCRUBBING,
        EXPORTING,
    }

    private lateinit var binding: ActivityVideoCutEditorBinding
    private val viewModel: VideoCutEditorViewModel by viewModels()

    private lateinit var videoUri: Uri
    private var initialCuts: List<VideoCut> = emptyList()
    private var autoSaveToGallery: Boolean = true
    private var videoMetadata: VideoMetadata? = null

    private var player: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private var scrubSeekController: ScrubSeekController? = null
    private var interactionMode: InteractionMode = InteractionMode.IDLE

    private lateinit var cutAdapter: CutItemAdapter

    private var previewJob: Job? = null
    private var previewRequestId: UUID? = null
    private var activeAlertDialog: AlertDialog? = null

    private var editingBookendIsIntro: Boolean = true
    private var introTimelineButton: LinearLayout? = null
    private var outroTimelineButton: LinearLayout? = null
    private var introCardThumbnail: Bitmap? = null
    private var outroCardThumbnail: Bitmap? = null
    private var bookendThumbJob: Job? = null

    private val bookendEditorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        when (val parsed = VideoBookendEditorActivity.parseResult(this, activityResult.resultCode, activityResult.data)) {
            is VideoBookendEditorActivity.EditorResult.Saved -> {
                applyBookendChange(editingBookendIsIntro, parsed.configuration)
            }
            is VideoBookendEditorActivity.EditorResult.Removed -> {
                applyBookendChange(editingBookendIsIntro, null)
            }
            is VideoBookendEditorActivity.EditorResult.Cancelled -> Unit
        }
    }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pendingFile = viewModel.pendingGallerySaveFile
        viewModel.pendingGallerySaveFile = null
        if (pendingFile == null) return@registerForActivityResult
        if (granted) {
            saveFileAndComplete(pendingFile)
        } else {
            presentAlert(
                title = getString(R.string.vce_alert_save_error_title),
                message = getString(R.string.vce_permission_denied_save),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val parsedUri = IntentCompat.getParcelableExtra(intent, EXTRA_VIDEO_URI, Uri::class.java)
        if (parsedUri == null) {
            finish()
            return
        }
        videoUri = parsedUri
        initialCuts = IntentCompat.getParcelableArrayListExtra(
            intent,
            EXTRA_INITIAL_CUTS,
            VideoCut::class.java,
        ) ?: emptyList()
        autoSaveToGallery = intent.getBooleanExtra(EXTRA_AUTO_SAVE_TO_GALLERY, true)
        val introEnabled = intent.getBooleanExtra(EXTRA_INTRO_ENABLED, true)
        val outroEnabled = intent.getBooleanExtra(EXTRA_OUTRO_ENABLED, true)
        val hasInitialIntro = intent.getBooleanExtra(EXTRA_HAS_INITIAL_INTRO, false)
        val hasInitialOutro = intent.getBooleanExtra(EXTRA_HAS_INITIAL_OUTRO, false)
        val initialIntro = if (hasInitialIntro) {
            BookendTransferStore.consume(this, intent.getStringExtra(EXTRA_INITIAL_INTRO_TOKEN))
        } else {
            VideoBookendPreferences.load(this, isIntro = true)
        }
        val initialOutro = if (hasInitialOutro) {
            BookendTransferStore.consume(this, intent.getStringExtra(EXTRA_INITIAL_OUTRO_TOKEN))
        } else {
            VideoBookendPreferences.load(this, isIntro = false)
        }
        viewModel.initializeBookendsIfNeeded(
            introEnabled = introEnabled,
            outroEnabled = outroEnabled,
            initialIntro = initialIntro,
            initialOutro = initialOutro,
        )

        binding = DataBindingUtil.setContentView(this, R.layout.activity_video_cut_editor)
        binding.handlers = this
        binding.uiState = viewModel.uiState.value

        applyEdgeToEdgeInsets()
        setupTransitionSeekBar()
        setupCutsList()
        setupPlayer()
        setupTimelineCallbacks()
        setupTimelineBookendButtons()
        observeUiState()
        startPlaybackSyncLoop()
        loadVideoMetadata()
        refreshBookendThumbnailsAndUI()
    }

    override fun onStart() {
        super.onStart()
        viewModel.restorePlayerAfterBackground()
        binding.timelineView.ensureThumbnailsLoaded()
    }

    override fun onResume() {
        super.onResume()
        binding.timelineView.ensureThumbnailsLoaded()
    }

    override fun onStop() {
        super.onStop()
        binding.timelineView.resetTransientInteractionState()
        binding.timelineView.cancelThumbnailLoading()
        cancelPreviewPreparation()
        if (!isChangingConfigurations) {
            // Free hardware video codec while CutPreviewActivity or another screen is foreground,
            // while keeping playback running seamlessly across device rotations.
            viewModel.releaseHardwareDecoderForBackground()
            if (interactionMode == InteractionMode.PLAYING ||
                interactionMode == InteractionMode.USER_SCRUBBING
            ) {
                interactionMode = InteractionMode.IDLE
            }
            viewModel.updatePlayingOnly(false)
            if (viewModel.uiState.value.isExporting && isFinishing) {
                viewModel.cancelExport()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        activeAlertDialog?.dismiss()
        activeAlertDialog = null
        bookendThumbJob?.cancel()
        cancelPreviewPreparation()
        if (isFinishing) {
            PreviewCompositionCache.clear()
        }
        scrubSeekController?.release()
        scrubSeekController = null
        playerListener?.let { player?.removeListener(it) }
        playerListener = null
        binding.playerView.player = null
        player = null
        binding.timelineView.release()
        introCardThumbnail?.let { if (!it.isRecycled) it.recycle() }
        outroCardThumbnail?.let { if (!it.isRecycled) it.recycle() }
        introCardThumbnail = null
        outroCardThumbnail = null
    }

    // region VideoCutEditorHandlers

    override fun onCancelClicked() {
        cancelPreviewPreparation()
        if (viewModel.uiState.value.isExporting) {
            viewModel.cancelExport()
            interactionMode = InteractionMode.IDLE
        }
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDoneClicked() {
        if (previewRequestId != null || viewModel.uiState.value.isExporting) return
        viewModel.normalizeCuts()
        syncViewsWithModel(scrollToSelected = false)

        val outputFile = try {
            VideoCutFileManager.makeOutputFile(this).also {
                VideoCutFileManager.remove(this, it)
            }
        } catch (error: Throwable) {
            presentAlert(
                title = getString(R.string.vce_alert_export_error_title),
                message = error.localizedDescription(),
            )
            return
        }

        interactionMode = InteractionMode.EXPORTING
        player?.pause()
        viewModel.updatePlayingOnly(false)
        viewModel.startExport(
            context = applicationContext,
            sourceUri = videoUri,
            outputFile = outputFile,
        )
    }

    override fun onPlayPauseClicked() {
        val activePlayer = player ?: return
        if (activePlayer.isPlaying) {
            activePlayer.pause()
            interactionMode = InteractionMode.IDLE
            viewModel.updatePlayingOnly(false)
        } else {
            if (activePlayer.playbackState == Player.STATE_ENDED) {
                activePlayer.seekTo(0L)
            }
            activePlayer.play()
            interactionMode = InteractionMode.PLAYING
            viewModel.updatePlayingOnly(true)
        }
    }

    override fun onTransitionButtonClicked(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val current = viewModel.uiState.value.transitionSettings.transition
        VideoTransition.entries.forEachIndexed { index, transition ->
            popup.menu.add(0, index, index, BookendLabels.label(this, transition)).apply {
                isCheckable = true
                isChecked = transition == current
            }
        }
        popup.menu.setGroupCheckable(0, true, true)
        popup.setOnMenuItemClickListener { item ->
            val selected = VideoTransition.entries.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
            viewModel.setTransition(selected)
            true
        }
        popup.show()
    }

    override fun onAddCutClicked() {
        val currentSec = binding.timelineView.currentTime
        when (val result = viewModel.addCutAt(currentSec)) {
            is VideoCutEditorViewModel.AddCutResult.VideoTooShort -> {
                presentAlert(
                    title = getString(R.string.vce_alert_video_too_short_title),
                    message = getString(R.string.vce_alert_video_too_short_message),
                )
            }

            is VideoCutEditorViewModel.AddCutResult.Added -> {
                player?.pause()
                interactionMode = InteractionMode.IDLE
                viewModel.updatePlayingOnly(false)
                syncViewsWithModel(scrollToSelected = false)
                binding.timelineView.setCurrentTime(result.centerTimeSec, animated = false)
                scrubSeekController?.finishScrubSeek(result.centerTimeSec)
                binding.cutsRecyclerView.smoothScrollToPosition(cutAdapter.adapterPositionForCut(result.index))
            }
        }
    }

    override fun onPreviewClicked() {
        if (previewRequestId != null || viewModel.uiState.value.isExporting) return
        val metadata = videoMetadata ?: return
        val selectedCuts = VideoCutValidator.clampedCuts(viewModel.cuts, metadata.durationSec)
        if (selectedCuts.isEmpty()) {
            presentAlert(
                title = getString(R.string.vce_alert_nothing_to_preview_title),
                message = getString(R.string.vce_alert_nothing_to_preview_message),
            )
            return
        }

        player?.pause()
        scrubSeekController?.cancelPendingSeeks()
        interactionMode = InteractionMode.IDLE
        viewModel.updatePlayingOnly(false)

        val settings = viewModel.uiState.value.transitionSettings
        val activeIntro = viewModel.activeIntroConfiguration
        val activeOutro = viewModel.activeOutroConfiguration
        val cacheKey = PreviewCompositionCache.Key(
            cuts = selectedCuts,
            settings = settings,
            intro = activeIntro,
            outro = activeOutro,
        )
        PreviewCompositionCache.getIfMatches(cacheKey)?.let { cachedToken ->
            startActivity(CutPreviewActivity.createIntent(this, cachedToken))
            return
        }

        val requestId = UUID.randomUUID()
        previewRequestId = requestId
        viewModel.setPreparingPreview(true)

        previewJob = lifecycleScope.launch {
            try {
                val bookendSession = viewModel.getOrCreateExporter(applicationContext).bookendSession
                val introBookend = activeIntro?.let { cfg ->
                    val audio = bookendSession.preparePreviewAudio(cfg)
                    PreviewBookendMedia(
                        configuration = cfg.validated(),
                        audioFile = audio?.first,
                        audioDurationUs = audio?.second ?: 0L,
                    )
                }
                val outroBookend = activeOutro?.let { cfg ->
                    val audio = bookendSession.preparePreviewAudio(cfg)
                    PreviewBookendMedia(
                        configuration = cfg.validated(),
                        audioFile = audio?.first,
                        audioDurationUs = audio?.second ?: 0L,
                    )
                }
                val session = withContext(Dispatchers.Default) {
                    val schedule = TransitionScheduleCalculator.buildWithBookends(
                        cuts = selectedCuts,
                        settings = settings,
                        introDurationSec = introBookend?.configuration?.duration,
                        outroDurationSec = outroBookend?.configuration?.duration,
                    )
                    PreviewSession(
                        sourceUri = videoUri,
                        cuts = selectedCuts,
                        settings = settings,
                        metadata = metadata,
                        schedule = schedule,
                        introBookend = introBookend,
                        outroBookend = outroBookend,
                    )
                }
                if (!canPresentPreview(requestId)) return@launch
                val token = PreviewCompositionCache.put(cacheKey, session)
                finishPreviewPreparation(requestId)
                startActivity(CutPreviewActivity.createIntent(this@VideoCutEditorActivity, token))
            } catch (cancelled: CancellationException) {
                finishPreviewPreparation(requestId)
                throw cancelled
            } catch (error: Throwable) {
                if (!canPresentPreview(requestId)) return@launch
                finishPreviewPreparation(requestId)
                presentAlert(
                    title = getString(R.string.vce_alert_preview_error_title),
                    message = error.localizedDescription(),
                )
            }
        }
    }

    override fun onCancelProgressClicked() {
        if (previewRequestId != null) {
            cancelPreviewPreparation()
            return
        }
        viewModel.cancelExport()
        interactionMode = InteractionMode.IDLE
    }

    // endregion

    private fun applyEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
            )
            insets
        }
    }

    private fun setupTransitionSeekBar() {
        binding.transitionDurationSeekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val duration = VideoTransitionSettings.MIN_DURATION_SEC + progress * 0.1
                    viewModel.setTransitionDuration(duration)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            }
        )
    }

    private fun setupCutsList() {
        cutAdapter = CutItemAdapter(
            onSelectCut = { index -> selectHighlight(index) },
            onDeleteCut = { index -> deleteCutAt(index) },
            onEditBookend = { isIntro -> openBookendEditor(isIntro) },
        )
        binding.cutsRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@VideoCutEditorActivity)
            adapter = cutAdapter
        }

        // Compact (72dp) vs wide (66dp) row height leaving more vertical space for the list.
        val isWide = resources.configuration.screenWidthDp >= 700 &&
            resources.configuration.screenWidthDp > resources.configuration.screenHeightDp * 1.15f
        val rowHeightDp = if (isWide) 66f else 72f
        cutAdapter.setRowHeightPx((rowHeightDp * resources.displayMetrics.density).roundToInt())

        cutAdapter.attachTouchGestures(
            recyclerView = binding.cutsRecyclerView,
            onMove = { from, to -> moveCut(from, to) },
            onDragFinished = {
                // Re-bind rows after drag settles so "1.", "2.", ... numbering stays accurate.
                submitAdapterList(viewModel.selectedCutIndex)
            },
        )
    }

    private fun setupTimelineBookendButtons() {
        introTimelineButton = if (viewModel.introEnabled) {
            createTimelineBookendButton(isIntro = true)
        } else {
            null
        }
        outroTimelineButton = if (viewModel.outroEnabled) {
            createTimelineBookendButton(isIntro = false)
        } else {
            null
        }
        binding.timelineView.setBookendViews(
            intro = introTimelineButton,
            outro = outroTimelineButton,
        )
    }

    private fun createTimelineBookendButton(isIntro: Boolean): LinearLayout {
        val density = resources.displayMetrics.density
        val pad = (4f * density).roundToInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(R.drawable.vce_bg_choice_card)
            setOnClickListener { openBookendEditor(isIntro) }
        }
        val image = ImageView(this).apply {
            id = android.R.id.icon
            layoutParams = LinearLayout.LayoutParams(
                (46f * density).roundToInt(),
                (24f * density).roundToInt(),
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
            val radius = 5f * density
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
        val label = TextView(this).apply {
            id = android.R.id.text1
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (2f * density).roundToInt()
            }
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        container.addView(image)
        container.addView(label)
        return container
    }

    private fun openBookendEditor(isIntro: Boolean) {
        if (previewRequestId != null || viewModel.uiState.value.isExporting) return
        binding.timelineView.resetTransientInteractionState()
        player?.pause()
        interactionMode = InteractionMode.IDLE
        viewModel.updatePlayingOnly(false)

        editingBookendIsIntro = isIntro
        val currentConfig = if (isIntro) viewModel.introConfiguration else viewModel.outroConfiguration
        val width = videoMetadata?.displayWidth?.takeIf { it > 0 } ?: 1920
        val height = videoMetadata?.displayHeight?.takeIf { it > 0 } ?: 1080
        val intent = VideoBookendEditorActivity.createIntent(
            context = this,
            isIntro = isIntro,
            configuration = currentConfig,
            outputWidth = width,
            outputHeight = height,
        )
        bookendEditorLauncher.launch(intent)
    }

    private fun applyBookendChange(isIntro: Boolean, configuration: VideoBookendConfiguration?) {
        if (isIntro) {
            viewModel.setIntroConfiguration(configuration)
        } else {
            viewModel.setOutroConfiguration(configuration)
        }
        runCatching { VideoBookendPreferences.save(this, configuration, isIntro) }
        PreviewCompositionCache.clear()
        refreshBookendThumbnailsAndUI()
    }

    private fun refreshBookendThumbnailsAndUI() {
        bookendThumbJob?.cancel()
        val introConfig = viewModel.activeIntroConfiguration
        val outroConfig = viewModel.activeOutroConfiguration
        updateTimelineBookendButton(introTimelineButton, isIntro = true, config = introConfig, thumb = null)
        updateTimelineBookendButton(outroTimelineButton, isIntro = false, config = outroConfig, thumb = null)
        submitAdapterList(viewModel.selectedCutIndex)

        if (introConfig == null && outroConfig == null) {
            introCardThumbnail?.let { if (!it.isRecycled) it.recycle() }
            outroCardThumbnail?.let { if (!it.isRecycled) it.recycle() }
            introCardThumbnail = null
            outroCardThumbnail = null
            return
        }

        val density = resources.displayMetrics.density
        val cardW = (80f * density).roundToInt().coerceAtLeast(48)
        val cardH = (50f * density).roundToInt().coerceAtLeast(28)

        bookendThumbJob = lifecycleScope.launch {
            val newIntroThumb = introConfig?.let { cfg ->
                withContext(Dispatchers.Default) {
                    val renderer = VideoBookendRenderer(cfg, cardW, cardH)
                    try {
                        renderer.thumbnail(cfg.duration / 2.0)
                    } finally {
                        renderer.release()
                    }
                }
            }
            val newOutroThumb = outroConfig?.let { cfg ->
                withContext(Dispatchers.Default) {
                    val renderer = VideoBookendRenderer(cfg, cardW, cardH)
                    try {
                        renderer.thumbnail(cfg.duration / 2.0)
                    } finally {
                        renderer.release()
                    }
                }
            }
            val oldIntro = introCardThumbnail
            val oldOutro = outroCardThumbnail
            introCardThumbnail = newIntroThumb
            outroCardThumbnail = newOutroThumb
            updateTimelineBookendButton(introTimelineButton, isIntro = true, config = introConfig, thumb = newIntroThumb)
            updateTimelineBookendButton(outroTimelineButton, isIntro = false, config = outroConfig, thumb = newOutroThumb)
            submitAdapterList(viewModel.selectedCutIndex)
            if (oldIntro != null && oldIntro !== newIntroThumb && !oldIntro.isRecycled) oldIntro.recycle()
            if (oldOutro != null && oldOutro !== newOutroThumb && !oldOutro.isRecycled) oldOutro.recycle()
        }
    }

    private fun updateTimelineBookendButton(
        button: LinearLayout?,
        isIntro: Boolean,
        config: VideoBookendConfiguration?,
        thumb: Bitmap?,
    ) {
        if (button == null) return
        val icon = button.findViewById<ImageView>(android.R.id.icon)
        val label = button.findViewById<TextView>(android.R.id.text1)
        if (config == null) {
            button.setBackgroundResource(R.drawable.vce_bg_choice_card)
            icon.visibility = View.GONE
            label.setText(if (isIntro) R.string.vce_bookend_add_intro else R.string.vce_bookend_add_outro)
        } else {
            button.setBackgroundResource(R.drawable.vce_bg_bookend_card_configured)
            label.setText(if (isIntro) R.string.vce_bookend_intro else R.string.vce_bookend_outro)
            if (thumb != null && !thumb.isRecycled) {
                icon.visibility = View.VISIBLE
                icon.setImageBitmap(thumb)
            } else {
                icon.visibility = View.GONE
            }
        }
    }

    private fun submitAdapterList(selectedIndex: Int?) {
        cutAdapter.submitList(
            cuts = viewModel.cuts,
            selectedIndex = selectedIndex,
            introEnabled = viewModel.introEnabled,
            introConfig = viewModel.activeIntroConfiguration,
            introThumbnail = introCardThumbnail,
            outroEnabled = viewModel.outroEnabled,
            outroConfig = viewModel.activeOutroConfiguration,
            outroThumbnail = outroCardThumbnail,
        )
    }

    private fun setupPlayer() {
        val exoPlayer = viewModel.getOrCreatePlayer(applicationContext, videoUri)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (interactionMode != InteractionMode.USER_SCRUBBING &&
                    !viewModel.uiState.value.isExporting
                ) {
                    interactionMode = if (isPlaying) InteractionMode.PLAYING else InteractionMode.IDLE
                }
                viewModel.updatePlayingOnly(isPlaying)
            }
        }
        exoPlayer.addListener(listener)
        playerListener = listener
        player = exoPlayer
        scrubSeekController = ScrubSeekController(exoPlayer)
        binding.playerView.player = exoPlayer

        val isPlayingNow = exoPlayer.isPlaying || exoPlayer.playWhenReady
        interactionMode = when {
            viewModel.uiState.value.isExporting -> InteractionMode.EXPORTING
            isPlayingNow -> InteractionMode.PLAYING
            else -> InteractionMode.IDLE
        }
        viewModel.updatePlaybackTime(
            currentTimeSec = exoPlayer.currentPosition.coerceAtLeast(0L) / 1000.0,
            isPlaying = isPlayingNow,
        )
    }

    private fun setupTimelineCallbacks() {
        val timeline = binding.timelineView
        timeline.automaticallySelectsCutsWhileScrubbing = true
        timeline.onSelectionChanged = { index ->
            viewModel.selectCut(index)
            synchronizeSelectedRow(
                index = index,
                scroll = timeline.interaction != VideoTimelineView.Interaction.USER_SCRUBBING,
            )
        }
        timeline.onSelectedCutChanged = { index ->
            selectHighlight(index)
        }
        timeline.onSeekRequested = { timeSec ->
            if (previewRequestId == null) {
                scrubSeekController?.requestScrubSeek(timeSec)
            }
        }
        timeline.onFinalSeekRequested = { timeSec ->
            scrubSeekController?.finishScrubSeek(timeSec)
        }
        timeline.onCurrentTimeChanged = { timeSec ->
            viewModel.updateCurrentTimeOnly(timeSec)
        }
        timeline.onScrubbingChanged = { isScrubbing ->
            if (isScrubbing) {
                player?.pause()
                interactionMode = InteractionMode.USER_SCRUBBING
                viewModel.updatePlayingOnly(false)
            } else {
                interactionMode = InteractionMode.IDLE
                synchronizeSelectedRow(viewModel.selectedCutIndex, scroll = true)
            }
        }
        timeline.onSelectedCutUpdated = { updatedCut ->
            val index = viewModel.updateSelectedCut(updatedCut)
            if (index != null) {
                cutAdapter.updateCutRow(index, updatedCut, selected = true)
            }
        }
        timeline.onInteractionChanged = { interaction ->
            if (interaction != VideoTimelineView.Interaction.IDLE) {
                player?.pause()
                interactionMode = InteractionMode.USER_SCRUBBING
                viewModel.updatePlayingOnly(false)
            } else if (interactionMode == InteractionMode.USER_SCRUBBING) {
                interactionMode = InteractionMode.IDLE
            }
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        if (state.isExporting) {
                            interactionMode = InteractionMode.EXPORTING
                        } else if (interactionMode == InteractionMode.EXPORTING) {
                            interactionMode = InteractionMode.IDLE
                        }
                        binding.uiState = state
                        binding.executePendingBindings()
                    }
                }
                launch {
                    viewModel.exportOutcome.collect { outcome ->
                        if (outcome == null) return@collect
                        viewModel.consumeExportOutcome()
                        interactionMode = InteractionMode.IDLE
                        when (outcome) {
                            is VideoCutEditorViewModel.ExportOutcome.Succeeded -> {
                                if (autoSaveToGallery) {
                                    persistToGalleryOrRequestPermission(outcome.file)
                                } else {
                                    finishWithExportedFile(outcome.file)
                                }
                            }
                            is VideoCutEditorViewModel.ExportOutcome.Failed -> {
                                presentAlert(
                                    title = getString(R.string.vce_alert_export_error_title),
                                    message = outcome.error.localizedDescription(),
                                )
                            }
                        }
                    }
                }
                launch {
                    viewModel.gallerySaveOutcome.collect { outcome ->
                        when (outcome) {
                            null -> Unit
                            is VideoCutEditorViewModel.GallerySaveOutcome.Saved -> {
                                presentAlert(
                                    title = getString(R.string.vce_alert_saved_title),
                                    message = getString(R.string.vce_alert_saved_message),
                                ) {
                                    viewModel.consumeGallerySaveOutcome()
                                    finishWithExportedFile(outcome.file)
                                }
                            }
                            is VideoCutEditorViewModel.GallerySaveOutcome.Failed -> {
                                viewModel.consumeGallerySaveOutcome()
                                presentAlert(
                                    title = getString(R.string.vce_alert_save_error_title),
                                    message = outcome.error.localizedDescription(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun startPlaybackSyncLoop() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    val activePlayer = player
                    if (activePlayer != null &&
                        previewRequestId == null &&
                        !viewModel.uiState.value.isExporting &&
                        interactionMode != InteractionMode.USER_SCRUBBING &&
                        interactionMode != InteractionMode.EXPORTING
                    ) {
                        val currentSec = activePlayer.currentPosition.coerceAtLeast(0L) / 1000.0
                        viewModel.updatePlaybackTime(currentSec, activePlayer.isPlaying)
                        binding.timelineView.updatePlayhead(currentSec)
                    }
                    delay(PLAYBACK_SYNC_INTERVAL_MS)
                }
            }
        }
    }

    private fun loadVideoMetadata() {
        lifecycleScope.launch {
            val metadata = withContext(Dispatchers.IO) {
                runCatching { AndroidVideoMetadataReader(this@VideoCutEditorActivity).read(videoUri) }
                    .getOrNull()
            } ?: return@launch

            videoMetadata = metadata
            applyVideoAspectRatio(metadata)
            viewModel.initializeIfNeeded(initialCuts, metadata.durationSec)
            binding.timelineView.bindVideo(videoUri, metadata.durationSec)
            val currentSec = (player?.currentPosition ?: 0L).coerceAtLeast(0L) / 1000.0
            binding.timelineView.setCurrentTime(currentSec, animated = false)
            syncViewsWithModel(scrollToSelected = false)
        }
    }

    private fun applyVideoAspectRatio(metadata: VideoMetadata) {
        if (metadata.displayWidth <= 0 || metadata.displayHeight <= 0) return
        val lp = binding.videoContainer.layoutParams as? ConstraintLayout.LayoutParams ?: return
        lp.dimensionRatio = "${metadata.displayWidth}:${metadata.displayHeight}"

        // Compact portrait cap: video height <= 30% of available screen height so more cuts stay visible.
        val isWide = resources.configuration.screenWidthDp >= 700 &&
            resources.configuration.screenWidthDp > resources.configuration.screenHeightDp * 1.15f
        if (!isWide) {
            val maxHeightPx = (resources.displayMetrics.heightPixels * 0.30f).roundToInt()
            lp.matchConstraintMaxHeight = maxHeightPx
        }
        binding.videoContainer.layoutParams = lp
    }

    private fun syncViewsWithModel(scrollToSelected: Boolean) {
        binding.timelineView.cuts = viewModel.cuts
        binding.timelineView.selectedCutIndex = viewModel.selectedCutIndex
        submitAdapterList(viewModel.selectedCutIndex)
        if (scrollToSelected) {
            viewModel.selectedCutIndex?.let {
                binding.cutsRecyclerView.smoothScrollToPosition(cutAdapter.adapterPositionForCut(it))
            }
        }
    }

    private fun synchronizeSelectedRow(index: Int?, scroll: Boolean) {
        submitAdapterList(index)
        if (scroll && index != null && index in viewModel.cuts.indices) {
            binding.cutsRecyclerView.smoothScrollToPosition(cutAdapter.adapterPositionForCut(index))
        }
    }

    private fun selectHighlight(index: Int) {
        val cut = viewModel.cuts.getOrNull(index) ?: return
        viewModel.selectCut(index)
        binding.timelineView.scrollToCut(index, animated = false)
        scrubSeekController?.finishScrubSeek(cut.startTime)
        interactionMode = InteractionMode.IDLE
        player?.pause()
        viewModel.updatePlaybackTime(cut.startTime, isPlaying = false)
        submitAdapterList(index)
    }

    private fun deleteCutAt(index: Int) {
        if (!viewModel.deleteCut(index)) return
        binding.timelineView.cuts = viewModel.cuts
        binding.timelineView.selectedCutIndex = viewModel.selectedCutIndex
        cutAdapter.removeCutLocally(index)
        // Re-number remaining rows cleanly after removal animation.
        binding.cutsRecyclerView.post {
            submitAdapterList(viewModel.selectedCutIndex)
        }
    }

    private fun moveCut(fromIndex: Int, toIndex: Int) {
        if (!viewModel.moveCut(fromIndex, toIndex)) return
        binding.timelineView.cuts = viewModel.cuts
        binding.timelineView.selectedCutIndex = viewModel.selectedCutIndex
    }

    private fun canPresentPreview(requestId: UUID): Boolean =
        previewRequestId == requestId && !isFinishing && !isDestroyed

    private fun finishPreviewPreparation(requestId: UUID) {
        if (previewRequestId != requestId) return
        previewRequestId = null
        previewJob = null
        viewModel.setPreparingPreview(false)
    }

    private fun cancelPreviewPreparation() {
        val activeId = previewRequestId ?: return
        previewJob?.cancel()
        finishPreviewPreparation(activeId)
    }

    private fun persistToGalleryOrRequestPermission(exportedFile: File) {
        val needsLegacyPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED

        if (needsLegacyPermission) {
            viewModel.pendingGallerySaveFile = exportedFile
            legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            saveFileAndComplete(exportedFile)
        }
    }

    private fun saveFileAndComplete(exportedFile: File) {
        viewModel.saveExportedFileToGallery(applicationContext, exportedFile)
    }

    private fun finishWithExportedFile(exportedFile: File) {
        val resultIntent = Intent().apply {
            putExtra(EXTRA_OUTPUT_FILE_PATH, exportedFile.absolutePath)
            viewModel.activeIntroConfiguration?.let { intro ->
                putExtra(EXTRA_RESULT_INTRO_TOKEN, BookendTransferStore.write(this@VideoCutEditorActivity, intro))
            }
            viewModel.activeOutroConfiguration?.let { outro ->
                putExtra(EXTRA_RESULT_OUTRO_TOKEN, BookendTransferStore.write(this@VideoCutEditorActivity, outro))
            }
        }
        setResult(Activity.RESULT_OK, resultIntent)
        finish()
    }

    private fun presentAlert(
        title: String,
        message: String,
        onDismissed: (() -> Unit)? = null,
    ) {
        if (isFinishing || isDestroyed) return
        activeAlertDialog?.dismiss()
        activeAlertDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(R.string.vce_action_ok) { _, _ ->
                activeAlertDialog = null
                onDismissed?.invoke()
            }
            .show()
    }

    private fun Throwable.localizedDescription(): String = when (this) {
        is VideoCutExporter.ExportException.MissingVideoTrack ->
            getString(R.string.vce_error_missing_video_track)
        is VideoCutExporter.ExportException.NoOutputContent ->
            getString(R.string.vce_error_no_output_content)
        is VideoMerger.InsufficientDiskSpaceException ->
            getString(R.string.vce_error_insufficient_disk_space)
        is VideoMerger.NoValidVideoException ->
            getString(R.string.vce_error_no_valid_video)
        is VideoBookendSession.InvalidBookendAudioException ->
            getString(R.string.vce_error_invalid_bookend_audio)
        else -> localizedMessage?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
    }

    companion object {
        private const val EXTRA_VIDEO_URI = "extra_video_uri"
        private const val EXTRA_INITIAL_CUTS = "extra_initial_cuts"
        private const val EXTRA_AUTO_SAVE_TO_GALLERY = "extra_auto_save_to_gallery"
        private const val EXTRA_INTRO_ENABLED = "extra_intro_enabled"
        private const val EXTRA_OUTRO_ENABLED = "extra_outro_enabled"
        private const val EXTRA_HAS_INITIAL_INTRO = "extra_has_initial_intro"
        private const val EXTRA_HAS_INITIAL_OUTRO = "extra_has_initial_outro"
        private const val EXTRA_INITIAL_INTRO_TOKEN = "extra_initial_intro_token"
        private const val EXTRA_INITIAL_OUTRO_TOKEN = "extra_initial_outro_token"
        private const val EXTRA_OUTPUT_FILE_PATH = "extra_output_file_path"
        private const val EXTRA_RESULT_INTRO_TOKEN = "extra_result_intro_token"
        private const val EXTRA_RESULT_OUTRO_TOKEN = "extra_result_outro_token"
        private const val PLAYBACK_SYNC_INTERVAL_MS = 33L

        fun createIntent(
            context: Context,
            videoUri: Uri,
            cuts: List<VideoCut> = emptyList(),
            autoSaveToGallery: Boolean = true,
        ): Intent = createIntent(
            context = context,
            input = VideoCutEditorInput(
                videoUri = videoUri,
                cuts = cuts,
                autoSaveToGallery = autoSaveToGallery,
            ),
        )

        fun createIntent(
            context: Context,
            input: VideoCutEditorInput,
        ): Intent = Intent(context, VideoCutEditorActivity::class.java).apply {
            putExtra(EXTRA_VIDEO_URI, input.videoUri)
            putParcelableArrayListExtra(EXTRA_INITIAL_CUTS, ArrayList(input.cuts))
            putExtra(EXTRA_AUTO_SAVE_TO_GALLERY, input.autoSaveToGallery)
            putExtra(EXTRA_INTRO_ENABLED, input.introEnabled)
            putExtra(EXTRA_OUTRO_ENABLED, input.outroEnabled)
            putExtra(EXTRA_HAS_INITIAL_INTRO, input.hasInitialIntro)
            putExtra(EXTRA_HAS_INITIAL_OUTRO, input.hasInitialOutro)
            putExtra(EXTRA_INITIAL_INTRO_TOKEN, input.introTransferToken)
            putExtra(EXTRA_INITIAL_OUTRO_TOKEN, input.outroTransferToken)
        }

        fun parseOutputFile(resultIntent: Intent?): File? {
            val path = resultIntent?.getStringExtra(EXTRA_OUTPUT_FILE_PATH) ?: return null
            return File(path)
        }

        fun parseEditorResult(context: Context, resultIntent: Intent?): VideoCutEditorResult? {
            if (resultIntent == null) return null
            val outputFile = parseOutputFile(resultIntent)
            val intro = BookendTransferStore.consume(
                context,
                resultIntent.getStringExtra(EXTRA_RESULT_INTRO_TOKEN),
            )
            val outro = BookendTransferStore.consume(
                context,
                resultIntent.getStringExtra(EXTRA_RESULT_OUTRO_TOKEN),
            )
            return VideoCutEditorResult(
                outputFile = outputFile,
                intro = intro,
                outro = outro,
            )
        }
    }
}
