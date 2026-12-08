package com.github.noho501.videocuteditor.ui.bookend

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.bookend.BookendAnimationMath
import com.github.noho501.videocuteditor.bookend.VideoBookendRenderer
import com.github.noho501.videocuteditor.model.VideoBookendAlignment
import com.github.noho501.videocuteditor.model.VideoBookendBackground
import com.github.noho501.videocuteditor.model.VideoBookendColor
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoBookendEffect
import com.github.noho501.videocuteditor.model.VideoBookendFont
import com.github.noho501.videocuteditor.model.VideoBookendGradient
import com.github.noho501.videocuteditor.model.VideoBookendLayout
import com.github.noho501.videocuteditor.model.VideoBookendTemplate
import com.github.noho501.videocuteditor.model.VideoBookendText
import com.github.noho501.videocuteditor.storage.BookendTransferStore
import com.github.noho501.videocuteditor.storage.VideoCutFileManager
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-screen shared editor for Intro and Outro title clips, matching iOS `VideoBookendEditor`
 * feature-for-feature using native Android Views, Material 3 controls, and real-time preview.
 */
class VideoBookendEditorActivity : AppCompatActivity() {

    private val viewModel: VideoBookendEditorViewModel by viewModels()

    private lateinit var rootView: View
    private lateinit var titleText: TextView
    private lateinit var cancelButton: TextView
    private lateinit var doneButton: TextView
    private lateinit var previewContainer: FrameLayout
    private lateinit var previewImageView: ImageView
    private lateinit var previewShade: View
    private lateinit var previewTimeLabel: TextView
    private lateinit var playPauseButton: ImageButton
    private lateinit var loopButton: ImageButton
    private lateinit var previewScrubber: SeekBar
    private lateinit var controlsScrollView: ScrollView
    private lateinit var controlsContainer: LinearLayout

    private var outputWidth: Int = 1920
    private var outputHeight: Int = 1080
    private var isScrubbingPreview = false
    private var previewJob: Job? = null
    private var previewGeneration = 0
    private val thumbnailJobs = mutableListOf<Job>()
    private val activeAnimDrawables = mutableListOf<AnimationDrawable>()

    private var activeRenderer: VideoBookendRenderer? = null
    private var previewBufferA: Bitmap? = null
    private var previewBufferB: Bitmap? = null
    private var useBufferA = true

    private var mediaPlayer: MediaPlayer?
        get() = viewModel.retainedAudioPlayer
        set(value) { viewModel.retainedAudioPlayer = value }

    private var pendingImportKind: ImportKind = ImportKind.LOGO
    private val disclosureSummaries = mutableMapOf<String, TextView>()
    private var selectAudioButton: TextView? = null
    private var removeAudioButton: TextView? = null
    private var focusedEditText: EditText? = null

    private enum class ImportKind { LOGO, BACKGROUND, AUDIO }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) handlePickedAsset(uri, pendingImportKind)
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) handlePickedAsset(uri, pendingImportKind)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_video_bookend_editor)

        val isIntro = intent.getBooleanExtra(EXTRA_IS_INTRO, true)
        outputWidth = intent.getIntExtra(EXTRA_OUTPUT_WIDTH, 1920).coerceAtLeast(2)
        outputHeight = intent.getIntExtra(EXTRA_OUTPUT_HEIGHT, 1080).coerceAtLeast(2)

        if (!viewModel.initialized) {
            val token = intent.getStringExtra(EXTRA_INPUT_TOKEN)
            val initialConfig = BookendTransferStore.read(this, token)
            viewModel.initializeIfNeeded(
                initialConfig = initialConfig,
                isIntro = isIntro,
                defaultTitle = getString(
                    if (isIntro) R.string.vce_bookend_default_intro_title
                    else R.string.vce_bookend_default_outro_title
                ),
                defaultSubtitle = getString(R.string.vce_bookend_default_subtitle),
            )
        }

        bindViews()
        applyEdgeToEdgeAndImeInsets()
        setupTopBarAndPreview()
        buildControls()
    }

    override fun onStart() {
        super.onStart()
        // Resume seamlessly from the current playback time across rotations without resetting to 00:00.
        restartPreview(resetTime = false)
    }

    override fun onStop() {
        super.onStop()
        stopPreviewLoop(pauseAudio = !isChangingConfigurations)
        cancelThumbnailJobs()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPreviewLoop(pauseAudio = !isChangingConfigurations)
        if (!isChangingConfigurations) {
            releaseAudioPlayer()
        }
        activeRenderer?.release()
        activeRenderer = null
        previewBufferA?.let { if (!it.isRecycled) it.recycle() }
        previewBufferB?.let { if (!it.isRecycled) it.recycle() }
        previewBufferA = null
        previewBufferB = null
        if (isFinishing) {
            intent.getStringExtra(EXTRA_INPUT_TOKEN)?.let { BookendTransferStore.delete(this, it) }
        }
    }

    private fun bindViews() {
        rootView = findViewById(R.id.bookendRoot)
        titleText = findViewById(R.id.titleText)
        cancelButton = findViewById(R.id.cancelButton)
        doneButton = findViewById(R.id.doneButton)
        previewContainer = findViewById(R.id.previewContainer)
        previewImageView = findViewById(R.id.previewImageView)
        previewShade = findViewById(R.id.previewShade)
        previewTimeLabel = findViewById(R.id.previewTimeLabel)
        playPauseButton = findViewById(R.id.playPauseButton)
        loopButton = findViewById(R.id.loopButton)
        previewScrubber = findViewById(R.id.previewScrubber)
        controlsScrollView = findViewById(R.id.controlsScrollView)
        controlsContainer = findViewById(R.id.controlsContainer)
    }

    private fun applyEdgeToEdgeAndImeInsets() {
        val baseControlsBottomPx = dp(28)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = 0,
            )
            val bottomInset = max(bars.bottom, ime.bottom)
            controlsScrollView.updatePadding(bottom = bottomInset)
            controlsContainer.updatePadding(bottom = baseControlsBottomPx)

            // Shrink preview cap slightly when IME is open on compact portrait so the editor stays usable.
            val isLandscape = resources.configuration.screenWidthDp >= 700
            if (!isLandscape) {
                val lp = previewContainer.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
                if (lp != null) {
                    val targetPercent = if (ime.bottom > 0) 0.22f else 0.33f
                    if (lp.matchConstraintPercentHeight != targetPercent) {
                        lp.matchConstraintPercentHeight = targetPercent
                        previewContainer.layoutParams = lp
                    }
                }
            }
            if (ime.bottom > 0) {
                focusedEditText?.let { revealFocusedField(it) }
            }
            insets
        }
    }

    private fun setupTopBarAndPreview() {
        titleText.setText(
            if (viewModel.isIntro) R.string.vce_bookend_edit_intro else R.string.vce_bookend_edit_outro
        )
        cancelButton.setOnClickListener {
            setResult(Activity.RESULT_CANCELED)
            finish()
        }
        doneButton.setOnClickListener {
            val validated = viewModel.validatedDraft()
            val token = BookendTransferStore.write(this, validated)
            setResult(
                Activity.RESULT_OK,
                Intent()
                    .putExtra(EXTRA_RESULT_TOKEN, token)
                    .putExtra(EXTRA_RESULT_REMOVED, false),
            )
            finish()
        }

        val radius = dp(16).toFloat()
        previewContainer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        previewContainer.clipToOutline = true

        previewShade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, Color.argb(179, 0, 0, 0)),
        )

        playPauseButton.setOnClickListener { togglePlayback() }
        loopButton.setOnClickListener {
            viewModel.isLooping = !viewModel.isLooping
            updateLoopButtonAppearance()
        }
        updatePlayButtonAppearance()
        updateLoopButtonAppearance()

        previewScrubber.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isScrubbingPreview = true
                viewModel.isPlaying = false
                updatePlayButtonAppearance()
                runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
            }

            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val duration = viewModel.draft.validated().duration
                val targetSec = (progress / 1000.0) * duration
                viewModel.currentTimeSec = targetSec
                runCatching { mediaPlayer?.seekTo((targetSec * 1000.0).roundToInt()) }
                renderSingleFrameNow(targetSec)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isScrubbingPreview = false
            }
        })
    }

    private fun togglePlayback() {
        viewModel.isPlaying = !viewModel.isPlaying
        updatePlayButtonAppearance()
        val duration = viewModel.draft.validated().duration
        if (viewModel.currentTimeSec >= duration) {
            viewModel.currentTimeSec = 0.0
        }
        runCatching {
            val mp = mediaPlayer
            if (mp != null) {
                if (viewModel.isPlaying) {
                    val targetMs = (viewModel.currentTimeSec * 1000.0).roundToInt()
                    if (targetMs < mp.duration) {
                        mp.seekTo(targetMs)
                        mp.start()
                    }
                } else if (mp.isPlaying) {
                    mp.pause()
                }
            }
        }
    }

    private fun updatePlayButtonAppearance() {
        playPauseButton.setImageResource(
            if (viewModel.isPlaying) R.drawable.vce_ic_pause else R.drawable.vce_ic_play
        )
    }

    private fun updateLoopButtonAppearance() {
        val tint = if (viewModel.isLooping) {
            ContextCompat.getColor(this, R.color.vce_accent_yellow)
        } else {
            ContextCompat.getColor(this, R.color.vce_text_secondary)
        }
        loopButton.imageTintList = ColorStateList.valueOf(tint)
        loopButton.isSelected = viewModel.isLooping
    }

    // region Controls Construction

    private fun buildControls() {
        cancelThumbnailJobs()
        controlsContainer.removeAllViews()
        disclosureSummaries.clear()
        selectAudioButton = null
        removeAudioButton = null

        val draft = viewModel.draft

        // 1. Templates carousel
        val templateCards = VideoBookendTemplate.entries.map { template ->
            val previewConfig = VideoBookendConfiguration(template = template).let { base ->
                if (template == VideoBookendTemplate.SPORTS_DYNAMIC) {
                    base.copy(primaryColor = VideoBookendColor.fromColorInt(accentColor()))
                } else {
                    base
                }
            }
            makeVisualChoiceCard(
                label = BookendLabels.label(this, template),
                config = previewConfig,
                selected = draft.template == template,
                animated = false,
                placeholderIconRes = null,
            ) {
                viewModel.updateDraft { it.copy(template = template) }
                restartPreview()
            }
        }
        addSection(
            key = SECTION_TEMPLATE,
            title = getString(R.string.vce_bookend_section_template),
            contentViews = listOf(makeHorizontalCarousel(templateCards)),
            alwaysExpanded = true,
        )

        // 2. Logo selection card
        controlsContainer.addView(makeLogoRow(draft))
        if (draft.logoData != null) {
            val removeLogoBtn = makeActionButton(
                label = getString(R.string.vce_bookend_remove_logo),
                iconRes = R.drawable.vce_ic_trash,
                destructive = true,
            ) {
                viewModel.updateDraft { it.copy(logoData = null) }
                viewModel.logoFileName = null
                viewModel.expandedSections.remove(SECTION_LOGO_SETTINGS)
                buildControls()
                restartPreview()
            }
            addSection(
                key = SECTION_LOGO_SETTINGS,
                title = getString(R.string.vce_bookend_logo_settings),
                contentViews = listOf(
                    makeSliderRow(
                        label = getString(R.string.vce_bookend_logo_size),
                        value = draft.logoSize,
                        min = 0.08,
                        max = 0.6,
                    ) { v ->
                        viewModel.updateDraft { it.copy(logoSize = v) }
                        restartPreview()
                    },
                    removeLogoBtn,
                ),
                alwaysExpanded = false,
            )
        } else {
            addDivider()
        }

        // 3. Title field + Title Style collapsible
        controlsContainer.addView(
            makeTextInputRow(
                label = getString(R.string.vce_bookend_title),
                value = draft.title.text,
            ) { newText ->
                viewModel.updateDraft { it.copy(title = it.title.copy(text = newText)) }
                restartPreview()
            }
        )
        addTextStyleSection(
            key = SECTION_TITLE_STYLE,
            title = getString(R.string.vce_bookend_title_settings),
            text = draft.title,
            minSize = 20.0,
            maxSize = 160.0,
        ) { updater ->
            viewModel.updateDraft { it.copy(title = updater(it.title)) }
            restartPreview()
        }

        // 4. Subtitle field + Subtitle Style collapsible
        controlsContainer.addView(
            makeTextInputRow(
                label = getString(R.string.vce_bookend_subtitle),
                value = draft.subtitle.text,
            ) { newText ->
                viewModel.updateDraft { it.copy(subtitle = it.subtitle.copy(text = newText)) }
                restartPreview()
            }
        )
        addTextStyleSection(
            key = SECTION_SUBTITLE_STYLE,
            title = getString(R.string.vce_bookend_subtitle_settings),
            text = draft.subtitle,
            minSize = 16.0,
            maxSize = 120.0,
        ) { updater ->
            viewModel.updateDraft { it.copy(subtitle = updater(it.subtitle)) }
            restartPreview()
        }

        // 5. Background carousel (image-only thumbnails)
        val backgroundCards = VideoBookendBackground.entries.map { bgType ->
            val previewConfig = draft.copy(
                background = bgType,
                title = draft.title.copy(isVisible = false),
                subtitle = draft.subtitle.copy(isVisible = false),
                logoData = null,
            )
            val placeholder = if (bgType == VideoBookendBackground.IMAGE && draft.backgroundImageData == null) {
                R.drawable.vce_ic_add_photo
            } else {
                null
            }
            makeVisualChoiceCard(
                label = null,
                contentDesc = BookendLabels.label(this, bgType),
                config = previewConfig,
                selected = draft.background == bgType,
                animated = false,
                placeholderIconRes = placeholder,
                cardHeightDp = 58,
            ) {
                viewModel.updateDraft { it.copy(background = bgType) }
                if (bgType == VideoBookendBackground.TEMPLATE_DEFAULT) {
                    viewModel.expandedSections.remove(SECTION_BACKGROUND_SETTINGS)
                } else {
                    viewModel.expandedSections.insertIfAbsent(SECTION_BACKGROUND_SETTINGS)
                }
                val shouldPromptImage = bgType == VideoBookendBackground.IMAGE && viewModel.draft.backgroundImageData == null
                buildControls()
                restartPreview()
                if (shouldPromptImage) {
                    promptImageImport(ImportKind.BACKGROUND)
                }
            }
        }
        addSection(
            key = SECTION_BACKGROUND,
            title = getString(R.string.vce_bookend_section_background),
            contentViews = listOf(makeHorizontalCarousel(backgroundCards)),
            alwaysExpanded = true,
        )

        // 6. Dynamic Background Settings (only relevant controls for selected background type)
        addBackgroundSettingsSection(draft)

        // 7. Theme Colors quick swatches
        addSection(
            key = SECTION_THEME_COLORS,
            title = getString(R.string.vce_bookend_theme_colors),
            contentViews = listOf(makeThemeColorPalette(draft)),
            alwaysExpanded = true,
        )

        // 8. Custom Colors (collapsible)
        val palette = BookendAnimationMath.palette(draft.template)
        val customColorRow = makeHorizontalRow(
            makeColorSwatchButton(
                label = getString(R.string.vce_bookend_primary),
                color = draft.primaryColor ?: palette.primary,
            ) { selected ->
                viewModel.updateDraft { it.copy(primaryColor = selected) }
                restartPreview()
            },
            makeColorSwatchButton(
                label = getString(R.string.vce_bookend_secondary),
                color = draft.secondaryColor ?: palette.secondary,
            ) { selected ->
                viewModel.updateDraft { it.copy(secondaryColor = selected) }
                restartPreview()
            },
        )
        val resetColorsBtn = makeActionButton(
            label = getString(R.string.vce_bookend_reset_colors),
            iconRes = R.drawable.vce_ic_reset,
        ) {
            viewModel.updateDraft { it.copy(primaryColor = null, secondaryColor = null) }
            buildControls()
            restartPreview()
        }
        addSection(
            key = SECTION_CUSTOM_COLORS,
            title = getString(R.string.vce_bookend_custom_colors),
            contentViews = listOf(customColorRow, resetColorsBtn),
            alwaysExpanded = false,
        )

        // 9. Layout (collapsible with thumbnail previews)
        val layoutCards = VideoBookendLayout.entries.map { layout ->
            val placeholderLogo = draft.logoData ?: createStarLogoPlaceholderBytes()
            val sampleTitle = draft.title.text.ifEmpty { getString(R.string.vce_bookend_title) }
            val previewConfig = draft.copy(
                layout = layout,
                logoData = placeholderLogo,
                title = draft.title.copy(text = sampleTitle, isVisible = true),
            )
            makeVisualChoiceCard(
                label = BookendLabels.label(this, layout),
                config = previewConfig,
                selected = draft.layout == layout,
                animated = false,
                placeholderIconRes = null,
            ) {
                viewModel.updateDraft { it.copy(layout = layout) }
                updateSummary(SECTION_LAYOUT, BookendLabels.label(this, layout))
                restartPreview()
            }
        }
        addSection(
            key = SECTION_LAYOUT,
            title = getString(R.string.vce_bookend_layout),
            contentViews = listOf(makeHorizontalCarousel(layoutCards)),
            alwaysExpanded = false,
            summary = BookendLabels.label(this, draft.layout),
        )

        // 10. Entrance (collapsible with animated thumbnails + Animation Duration slider)
        addSection(
            key = SECTION_ENTRANCE,
            title = getString(R.string.vce_bookend_entrance),
            contentViews = listOf(
                makeEffectCarousel(draft, isEntrance = true),
                makeSliderRow(
                    label = getString(R.string.vce_bookend_animation_duration),
                    value = draft.animationDuration,
                    min = 0.1,
                    max = 2.0,
                ) { v ->
                    viewModel.updateDraft { it.copy(animationDuration = v) }
                    restartPreview()
                },
            ),
            alwaysExpanded = false,
            summary = BookendLabels.label(this, draft.entrance),
        )

        // 11. Exit (collapsible with animated thumbnails)
        addSection(
            key = SECTION_EXIT,
            title = getString(R.string.vce_bookend_exit),
            contentViews = listOf(makeEffectCarousel(draft, isEntrance = false)),
            alwaysExpanded = false,
            summary = BookendLabels.label(this, draft.exit),
        )

        // 12. Duration stepper row
        controlsContainer.addView(makeDurationStepperRow(draft.duration))
        addDivider()

        // 13. Audio section (collapsible)
        val audioSummary = when {
            draft.audioData == null -> getString(R.string.vce_common_none)
            !viewModel.audioFileName.isNullOrBlank() -> viewModel.audioFileName!!
            else -> getString(R.string.vce_bookend_audio_selected)
        }
        val selectAudio = makeActionButton(
            label = getString(
                if (draft.audioData != null) R.string.vce_bookend_replace_audio
                else R.string.vce_bookend_select_audio
            ),
            iconRes = R.drawable.vce_ic_waveform,
        ) {
            pendingImportKind = ImportKind.AUDIO
            openDocumentLauncher.launch(arrayOf("audio/*"))
        }
        val removeAudio = makeActionButton(
            label = getString(R.string.vce_bookend_remove_audio),
            iconRes = R.drawable.vce_ic_trash,
            destructive = true,
        ) {
            viewModel.updateDraft { it.copy(audioData = null) }
            viewModel.audioFileName = null
            releaseAudioPlayer()
            refreshAudioControls()
            updateSummary(SECTION_AUDIO, getString(R.string.vce_common_none))
            restartPreview()
        }
        selectAudioButton = selectAudio
        removeAudioButton = removeAudio
        refreshAudioControls()

        addSection(
            key = SECTION_AUDIO,
            title = getString(R.string.vce_bookend_audio),
            contentViews = listOf(
                makeHorizontalRow(selectAudio, removeAudio),
                makeSliderRow(
                    label = getString(R.string.vce_bookend_volume),
                    value = draft.audioVolume,
                    min = 0.0,
                    max = 1.0,
                ) { v ->
                    viewModel.updateDraft { it.copy(audioVolume = v) }
                    restartPreview()
                },
                makeSliderRow(
                    label = getString(R.string.vce_bookend_fade_in),
                    value = draft.audioFadeIn,
                    min = 0.0,
                    max = 2.0,
                ) { v ->
                    viewModel.updateDraft { it.copy(audioFadeIn = v) }
                    restartPreview()
                },
                makeSliderRow(
                    label = getString(R.string.vce_bookend_fade_out),
                    value = draft.audioFadeOut,
                    min = 0.0,
                    max = 2.0,
                ) { v ->
                    viewModel.updateDraft { it.copy(audioFadeOut = v) }
                    restartPreview()
                },
            ),
            alwaysExpanded = false,
            summary = audioSummary,
        )

        // 14. Destructive Remove Intro / Remove Outro button
        val removeBookendBtn = makeActionButton(
            label = getString(
                if (viewModel.isIntro) R.string.vce_bookend_remove_intro
                else R.string.vce_bookend_remove_outro
            ),
            iconRes = R.drawable.vce_ic_trash,
            destructive = true,
        ) {
            setResult(
                Activity.RESULT_OK,
                Intent().putExtra(EXTRA_RESULT_REMOVED, true),
            )
            finish()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply {
                topMargin = dp(8)
            }
        }
        controlsContainer.addView(removeBookendBtn)
    }

    private fun addBackgroundSettingsSection(draft: VideoBookendConfiguration) {
        when (draft.background) {
            VideoBookendBackground.TEMPLATE_DEFAULT -> Unit
            VideoBookendBackground.SOLID -> {
                addSection(
                    key = SECTION_BACKGROUND_SETTINGS,
                    title = getString(R.string.vce_bookend_background_settings),
                    contentViews = listOf(
                        makeColorSwatchButton(
                            label = getString(R.string.vce_bookend_first_color),
                            color = draft.backgroundColor,
                        ) { color ->
                            viewModel.updateDraft { it.copy(backgroundColor = color) }
                            restartPreview()
                        }
                    ),
                    alwaysExpanded = false,
                    summary = BookendLabels.label(this, draft.background),
                )
            }
            VideoBookendBackground.GRADIENT -> {
                addSection(
                    key = SECTION_BACKGROUND_SETTINGS,
                    title = getString(R.string.vce_bookend_background_settings),
                    contentViews = listOf(
                        makeHorizontalRow(
                            makeColorSwatchButton(
                                label = getString(R.string.vce_bookend_first_color),
                                color = draft.backgroundColor,
                            ) { color ->
                                viewModel.updateDraft { it.copy(backgroundColor = color) }
                                restartPreview()
                            },
                            makeColorSwatchButton(
                                label = getString(R.string.vce_bookend_second_color),
                                color = draft.gradientColor,
                            ) { color ->
                                viewModel.updateDraft { it.copy(gradientColor = color) }
                                restartPreview()
                            },
                        ),
                        makeChoicePopupButton(
                            label = getString(R.string.vce_bookend_gradient_direction),
                            currentValue = draft.gradientDirection,
                            entries = VideoBookendGradient.entries,
                            labelProvider = { BookendLabels.label(this, it) },
                        ) { selected ->
                            viewModel.updateDraft { it.copy(gradientDirection = selected) }
                            restartPreview()
                        },
                    ),
                    alwaysExpanded = false,
                    summary = BookendLabels.label(this, draft.background),
                )
            }
            VideoBookendBackground.IMAGE -> {
                val selectImg = makeActionButton(
                    label = getString(R.string.vce_bookend_select_image),
                    iconRes = R.drawable.vce_ic_add_photo,
                ) { promptImageImport(ImportKind.BACKGROUND) }
                val removeImg = makeActionButton(
                    label = getString(R.string.vce_bookend_remove_image),
                    iconRes = R.drawable.vce_ic_trash,
                    destructive = true,
                ) {
                    viewModel.updateDraft { it.copy(backgroundImageData = null) }
                    buildControls()
                    restartPreview()
                }
                addSection(
                    key = SECTION_BACKGROUND_SETTINGS,
                    title = getString(R.string.vce_bookend_background_settings),
                    contentViews = listOf(
                        makeHorizontalRow(selectImg, removeImg),
                        makeToggleRow(
                            label = getString(R.string.vce_bookend_aspect_fill),
                            checked = draft.imageAspectFill,
                        ) { checked ->
                            viewModel.updateDraft { it.copy(imageAspectFill = checked) }
                            restartPreview()
                        },
                        makeSliderRow(
                            label = getString(R.string.vce_bookend_image_scale),
                            value = draft.imageScale,
                            min = 0.5,
                            max = 3.0,
                        ) { v ->
                            viewModel.updateDraft { it.copy(imageScale = v) }
                            restartPreview()
                        },
                        makeSliderRow(
                            label = getString(R.string.vce_bookend_horizontal_position),
                            value = draft.imagePositionX,
                            min = -1.0,
                            max = 1.0,
                        ) { v ->
                            viewModel.updateDraft { it.copy(imagePositionX = v) }
                            restartPreview()
                        },
                        makeSliderRow(
                            label = getString(R.string.vce_bookend_vertical_position),
                            value = draft.imagePositionY,
                            min = -1.0,
                            max = 1.0,
                        ) { v ->
                            viewModel.updateDraft { it.copy(imagePositionY = v) }
                            restartPreview()
                        },
                        makeSliderRow(
                            label = getString(R.string.vce_bookend_blur),
                            value = draft.blur,
                            min = 0.0,
                            max = 40.0,
                        ) { v ->
                            viewModel.updateDraft { it.copy(blur = v) }
                            restartPreview()
                        },
                        makeSliderRow(
                            label = getString(R.string.vce_bookend_dark_overlay),
                            value = draft.darkOverlay,
                            min = 0.0,
                            max = 1.0,
                        ) { v ->
                            viewModel.updateDraft { it.copy(darkOverlay = v) }
                            restartPreview()
                        },
                    ),
                    alwaysExpanded = false,
                    summary = BookendLabels.label(this, draft.background),
                )
            }
        }
    }

    private fun addTextStyleSection(
        key: String,
        title: String,
        text: VideoBookendText,
        minSize: Double,
        maxSize: Double,
        onUpdate: ((VideoBookendText) -> VideoBookendText) -> Unit,
    ) {
        val styleRow = makeHorizontalRow(
            makeChoicePopupButton(
                label = getString(R.string.vce_bookend_font_family),
                currentValue = text.font,
                entries = VideoBookendFont.entries,
                labelProvider = { BookendLabels.label(this, it) },
            ) { selected ->
                onUpdate { it.copy(font = selected) }
                updateSummary(key, BookendLabels.label(this, selected))
            },
            makeColorSwatchButton(
                label = getString(R.string.vce_bookend_text_color),
                color = text.color,
            ) { color ->
                onUpdate { it.copy(color = color) }
            },
            makeChoicePopupButton(
                label = getString(R.string.vce_bookend_alignment),
                currentValue = text.alignment,
                entries = VideoBookendAlignment.entries,
                labelProvider = { BookendLabels.label(this, it) },
            ) { selected ->
                onUpdate { it.copy(alignment = selected) }
            },
        )
        addSection(
            key = key,
            title = title,
            contentViews = listOf(
                makeToggleRow(getString(R.string.vce_bookend_visible), text.isVisible) { visible ->
                    onUpdate { it.copy(isVisible = visible) }
                },
                styleRow,
                makeSliderRow(
                    label = getString(R.string.vce_bookend_font_size),
                    value = text.fontSize,
                    min = minSize,
                    max = maxSize,
                ) { size ->
                    onUpdate { it.copy(fontSize = size) }
                },
                makeSliderRow(
                    label = getString(R.string.vce_bookend_font_weight),
                    value = text.weight,
                    min = -0.8,
                    max = 1.0,
                ) { w ->
                    onUpdate { it.copy(weight = w) }
                },
                makeToggleRow(getString(R.string.vce_bookend_shadow), text.shadow) { shadow ->
                    onUpdate { it.copy(shadow = shadow) }
                },
            ),
            alwaysExpanded = false,
            summary = BookendLabels.label(this, text.font),
        )
    }

    private fun makeEffectCarousel(draft: VideoBookendConfiguration, isEntrance: Boolean): View {
        val current = if (isEntrance) draft.entrance else draft.exit
        val cards = VideoBookendEffect.entries.map { effect ->
            val previewConfig = draft.copy(
                duration = 2.0,
                title = draft.title.copy(text = getString(R.string.vce_bookend_title), isVisible = true),
                entrance = if (isEntrance) effect else draft.entrance,
                exit = if (!isEntrance) effect else draft.exit,
            )
            makeVisualChoiceCard(
                label = BookendLabels.label(this, effect),
                config = previewConfig,
                selected = current == effect,
                animated = true,
                placeholderIconRes = null,
            ) {
                viewModel.updateDraft {
                    if (isEntrance) it.copy(entrance = effect) else it.copy(exit = effect)
                }
                val sectionKey = if (isEntrance) SECTION_ENTRANCE else SECTION_EXIT
                updateSummary(sectionKey, BookendLabels.label(this, effect))
                restartPreview()
            }
        }
        return makeHorizontalCarousel(cards)
    }

    private fun makeLogoRow(draft: VideoBookendConfiguration): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.vce_bg_cut_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(64)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            }
            setOnClickListener { promptImageImport(ImportKind.LOGO) }
        }

        val thumb = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val logoBytes = draft.logoData
            if (logoBytes != null) {
                val bmp = VideoBookendRenderer.decodeSampledBitmap(logoBytes, dp(48), dp(48))
                if (bmp != null) {
                    setImageBitmap(bmp)
                } else {
                    setImageResource(R.drawable.vce_ic_add_photo)
                }
            } else {
                setImageResource(R.drawable.vce_ic_add_photo)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }
        }
        container.addView(thumb)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            }
        }
        textCol.addView(TextView(this).apply {
            text = getString(R.string.vce_bookend_section_logo)
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        textCol.addView(TextView(this).apply {
            text = when {
                draft.logoData == null -> getString(R.string.vce_bookend_select_replace)
                !viewModel.logoFileName.isNullOrBlank() -> viewModel.logoFileName
                else -> getString(R.string.vce_bookend_bg_image)
            }
            setTextColor(ContextCompat.getColor(context, R.color.vce_text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        container.addView(textCol)

        container.addView(ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            setImageResource(R.drawable.vce_ic_chevron_right)
        })
        return container
    }

    private fun makeDurationStepperRow(currentDuration: Double): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        row.addView(TextView(this).apply {
            text = getString(R.string.vce_bookend_duration)
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val valueLabel = TextView(this).apply {
            text = VideoCutFormatting.durationSeconds(currentDuration)
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val minusBtn = makeStepperButton(getString(R.string.vce_bookend_minus))
        val plusBtn = makeStepperButton(getString(R.string.vce_bookend_plus))

        fun refreshBounds(durationSec: Double) {
            valueLabel.text = VideoCutFormatting.durationSeconds(durationSec)
            val canMinus = durationSec > VideoBookendConfiguration.MIN_DURATION_SEC + 0.01
            val canPlus = durationSec < VideoBookendConfiguration.MAX_DURATION_SEC - 0.01
            minusBtn.isEnabled = canMinus
            minusBtn.alpha = if (canMinus) 1f else 0.35f
            plusBtn.isEnabled = canPlus
            plusBtn.alpha = if (canPlus) 1f else 0.35f
        }

        minusBtn.setOnClickListener {
            val next = viewModel.stepDuration(-VideoBookendConfiguration.DURATION_STEP_SEC)
            refreshBounds(next)
            restartPreview()
        }
        plusBtn.setOnClickListener {
            val next = viewModel.stepDuration(VideoBookendConfiguration.DURATION_STEP_SEC)
            refreshBounds(next)
            restartPreview()
        }
        refreshBounds(currentDuration)

        row.addView(minusBtn)
        row.addView(valueLabel)
        row.addView(plusBtn)
        return row
    }

    private fun makeStepperButton(symbol: String): TextView = TextView(this).apply {
        text = symbol
        setTextColor(ContextCompat.getColor(context, R.color.vce_white))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.vce_bg_stepper_button)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    }

    private fun makeThemeColorPalette(draft: VideoBookendConfiguration): View {
        val selectedColor = draft.primaryColor ?: BookendAnimationMath.palette(draft.template).primary
        val candidates = listOf(
            accentColor(),
            0xFF34C759.toInt(),
            0xFFFF3B30.toInt(),
            0xFF007AFF.toInt(),
            0xFFFFD60A.toInt(),
            0xFFAF52DE.toInt(),
            0xFFFFFFFF.toInt(),
        )
        val uniqueColors = mutableListOf<Int>()
        for (c in candidates) {
            if (uniqueColors.none { it == c }) uniqueColors += c
        }

        val selectedInt = selectedColor.toColorInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val swatchViews = mutableListOf<Pair<Int, FrameLayout>>()

        fun updateSelection(chosenColorInt: Int) {
            for ((colorInt, frame) in swatchViews) {
                val isSelected = colorInt == chosenColorInt
                val strokeWidth = if (isSelected) dp(3) else dp(1)
                frame.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(colorInt)
                    setStroke(strokeWidth, Color.argb(220, 255, 255, 255))
                }
                frame.getChildAt(0).isVisible = isSelected
            }
        }

        for (colorInt in uniqueColors) {
            val frame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                    marginEnd = dp(10)
                }
                contentDescription = getString(R.string.vce_bookend_primary)
            }
            val check = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
                setImageResource(R.drawable.vce_ic_check)
                val isLight = (Color.red(colorInt) * 0.299 + Color.green(colorInt) * 0.587 + Color.blue(colorInt) * 0.114) > 186
                imageTintList = ColorStateList.valueOf(if (isLight) Color.BLACK else Color.WHITE)
            }
            frame.addView(check)
            frame.setOnClickListener {
                viewModel.updateDraft { it.copy(primaryColor = VideoBookendColor.fromColorInt(colorInt)) }
                updateSelection(colorInt)
                restartPreview()
            }
            swatchViews += colorInt to frame
            row.addView(frame)
        }
        updateSelection(selectedInt)

        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun addSection(
        key: String,
        title: String,
        contentViews: List<View>,
        alwaysExpanded: Boolean,
        summary: String? = null,
    ) {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = alwaysExpanded || viewModel.expandedSections.contains(key)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }
        contentViews.forEachIndexed { idx, child ->
            if (idx > 0) {
                val lp = (child.layoutParams as? LinearLayout.LayoutParams)
                    ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.topMargin = max(lp.topMargin, dp(10))
                child.layoutParams = lp
            }
            body.addView(child)
        }

        if (alwaysExpanded) {
            wrapper.addView(TextView(this).apply {
                text = title
                setTextColor(ContextCompat.getColor(context, R.color.vce_white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(2))
            })
        } else {
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(0, dp(6), 0, dp(6))
            }
            val titleView = TextView(this).apply {
                text = title
                setTextColor(ContextCompat.getColor(context, R.color.vce_white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            val summaryView = TextView(this).apply {
                text = summary.orEmpty()
                setTextColor(ContextCompat.getColor(context, R.color.vce_text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(6)
                }
            }
            val chevron = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                setImageResource(
                    if (body.isVisible) R.drawable.vce_ic_chevron_down else R.drawable.vce_ic_chevron_right
                )
            }
            disclosureSummaries[key] = summaryView
            header.addView(titleView)
            header.addView(summaryView)
            header.addView(chevron)
            header.setOnClickListener {
                val expand = !body.isVisible
                body.isVisible = expand
                if (expand) viewModel.expandedSections.add(key) else viewModel.expandedSections.remove(key)
                chevron.setImageResource(
                    if (expand) R.drawable.vce_ic_chevron_down else R.drawable.vce_ic_chevron_right
                )
            }
            wrapper.addView(header)
        }

        wrapper.addView(body)
        controlsContainer.addView(wrapper)
        addDivider()
    }

    private fun updateSummary(key: String, value: String) {
        disclosureSummaries[key]?.text = value
    }

    private fun addDivider() {
        controlsContainer.addView(View(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.vce_divider))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                max(1, dp(1) / 2),
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        })
    }

    private fun makeHorizontalCarousel(cards: List<View>): View {
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cards.forEachIndexed { idx, card ->
            val lp = (card.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (idx < cards.lastIndex) lp.marginEnd = dp(10)
            card.layoutParams = lp
            stack.addView(card)
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(stack)
        }
    }

    private fun makeVisualChoiceCard(
        label: String?,
        config: VideoBookendConfiguration,
        selected: Boolean,
        animated: Boolean,
        placeholderIconRes: Int?,
        contentDesc: String? = label,
        cardHeightDp: Int = 92,
        onSelected: () -> Unit,
    ): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(5), dp(4), dp(5))
            setBackgroundResource(if (selected) R.drawable.vce_bg_choice_card_selected else R.drawable.vce_bg_choice_card)
            contentDescription = contentDesc
            layoutParams = LinearLayout.LayoutParams(dp(88), dp(cardHeightDp))
        }

        val thumb = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(78), dp(44))
            scaleType = if (placeholderIconRes != null) ImageView.ScaleType.CENTER_INSIDE else ImageView.ScaleType.CENTER_CROP
            if (placeholderIconRes != null) {
                setImageResource(placeholderIconRes)
            }
        }
        card.addView(thumb)

        if (!label.isNullOrEmpty()) {
            card.addView(TextView(this).apply {
                text = label
                setTextColor(ContextCompat.getColor(context, R.color.vce_white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(4)
                }
            })
        }

        card.setOnClickListener {
            val parent = card.parent as? LinearLayout
            if (parent != null) {
                for (i in 0 until parent.childCount) {
                    val sibling = parent.getChildAt(i)
                    sibling.setBackgroundResource(
                        if (sibling === card) R.drawable.vce_bg_choice_card_selected
                        else R.drawable.vce_bg_choice_card
                    )
                }
            }
            onSelected()
        }

        if (placeholderIconRes == null) {
            val job = lifecycleScope.launch {
                val thumbW = dp(78).coerceAtLeast(32)
                val thumbH = dp(44).coerceAtLeast(20)
                if (animated) {
                    val frames = withContext(Dispatchers.Default) {
                        val renderer = VideoBookendRenderer(config, thumbW, thumbH)
                        try {
                            (0 until 12).map { idx ->
                                renderer.thumbnail(idx * config.duration / 12.0)
                            }
                        } finally {
                            renderer.release()
                        }
                    }
                    if (!isActive) return@launch
                    val anim = AnimationDrawable().apply {
                        isOneShot = false
                        val frameMs = ((config.duration * 1000.0) / frames.size).roundToInt().coerceAtLeast(60)
                        frames.forEach { bmp ->
                            addFrame(BitmapDrawable(resources, bmp), frameMs)
                        }
                    }
                    activeAnimDrawables += anim
                    thumb.setImageDrawable(anim)
                    anim.start()
                } else {
                    val bmp = withContext(Dispatchers.Default) {
                        val renderer = VideoBookendRenderer(config, thumbW, thumbH)
                        try {
                            renderer.thumbnail(config.duration / 2.0)
                        } finally {
                            renderer.release()
                        }
                    }
                    if (!isActive) return@launch
                    thumb.setImageBitmap(bmp)
                }
            }
            thumbnailJobs += job
        }
        return card
    }

    private fun makeTextInputRow(label: String, value: String, onChanged: (String) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(4)
            }
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.WRAP_CONTENT)
        })

        val editText = EditText(this).apply {
            setText(value)
            hint = label
            setHintTextColor(ContextCompat.getColor(context, R.color.vce_text_secondary))
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setBackgroundResource(R.drawable.vce_bg_input_field)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginStart = dp(10)
            }
            setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus) {
                    focusedEditText = v as EditText
                    revealFocusedField(v)
                } else if (focusedEditText === v) {
                    focusedEditText = null
                }
            }
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard(v)
                    v.clearFocus()
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    onChanged(s?.toString().orEmpty())
                }
            })
        }
        row.addView(editText)
        return row
    }

    private fun makeSliderRow(
        label: String,
        value: Double,
        min: Double,
        max: Double,
        onChanged: (Double) -> Unit,
    ): View {
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        stack.addView(TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.vce_text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        })
        val steps = 200
        val initialProgress = (((value - min) / (max - min).coerceAtLeast(0.0001)) * steps)
            .roundToInt()
            .coerceIn(0, steps)
        val seekBar = SeekBar(this).apply {
            this.max = steps
            this.progress = initialProgress
            contentDescription = label
            progressTintList = ColorStateList.valueOf(accentColor())
            thumbTintList = ColorStateList.valueOf(accentColor())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val mapped = min + (progress.toDouble() / steps.toDouble()) * (max - min)
                    onChanged(mapped)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        stack.addView(seekBar)
        return stack
    }

    private fun makeToggleRow(label: String, checked: Boolean, onChanged: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val toggle = MaterialSwitch(this).apply {
            isChecked = checked
            contentDescription = label
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
        row.addView(toggle)
        return row
    }

    private fun <T> makeChoicePopupButton(
        label: String,
        currentValue: T,
        entries: List<T>,
        labelProvider: (T) -> String,
        onSelected: (T) -> Unit,
    ): View {
        var selected = currentValue
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.vce_bg_choice_card)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            minimumHeight = dp(52)
        }
        val titleTv = TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.vce_text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val valueTv = TextView(this).apply {
            text = labelProvider(selected)
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(titleTv)
        box.addView(valueTv)
        box.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            entries.forEachIndexed { index, item ->
                popup.menu.add(0, index, index, labelProvider(item)).apply {
                    isCheckable = true
                    isChecked = item == selected
                }
            }
            popup.menu.setGroupCheckable(0, true, true)
            popup.setOnMenuItemClickListener { menuItem ->
                val chosen = entries.getOrNull(menuItem.itemId) ?: return@setOnMenuItemClickListener false
                selected = chosen
                valueTv.text = labelProvider(chosen)
                onSelected(chosen)
                true
            }
            popup.show()
        }
        return box
    }

    private fun makeColorSwatchButton(
        label: String,
        color: VideoBookendColor,
        onSelected: (VideoBookendColor) -> Unit,
    ): View {
        var current = color
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.vce_bg_choice_card)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            minimumHeight = dp(48)
        }
        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(8)
            }
        }
        fun refreshDot() {
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(current.toColorInt())
                setStroke(dp(1), Color.argb(180, 255, 255, 255))
            }
        }
        refreshDot()
        row.addView(dot)
        row.addView(TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.vce_white))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.setOnClickListener {
            BookendColorPickerDialog.show(
                context = this,
                title = label,
                initialColor = current,
            ) { chosen ->
                current = chosen
                refreshDot()
                onSelected(chosen)
            }
        }
        return row
    }

    private fun makeActionButton(
        label: String,
        iconRes: Int? = null,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val textColor = ContextCompat.getColor(
            this,
            if (destructive) R.color.vce_delete_red else R.color.vce_white,
        )
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.vce_bg_choice_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(48)
            if (iconRes != null) {
                val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate()
                drawable?.setBounds(0, 0, dp(18), dp(18))
                drawable?.setTint(textColor)
                setCompoundDrawablesRelative(drawable, null, null, null)
                compoundDrawablePadding = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeHorizontalRow(vararg children: View): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            children.forEachIndexed { idx, child ->
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                if (idx > 0) lp.marginStart = dp(8)
                child.layoutParams = lp
                addView(child)
            }
        }
    }

    private fun refreshAudioControls() {
        val hasAudio = viewModel.draft.audioData != null
        selectAudioButton?.text = getString(
            if (hasAudio) R.string.vce_bookend_replace_audio else R.string.vce_bookend_select_audio
        )
        removeAudioButton?.isVisible = hasAudio
    }

    // endregion

    // region Asset Import

    private fun promptImageImport(kind: ImportKind) {
        pendingImportKind = kind
        val options = arrayOf(
            getString(R.string.vce_bookend_photo_library),
            getString(R.string.vce_bookend_files),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(
                if (kind == ImportKind.LOGO) R.string.vce_bookend_section_logo
                else R.string.vce_bookend_section_background
            )
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickImageLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                } else {
                    openDocumentLauncher.launch(arrayOf("image/*"))
                }
            }
            .setNegativeButton(R.string.vce_action_cancel, null)
            .show()
    }

    private fun handlePickedAsset(uri: Uri, kind: ImportKind) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { readUriAsset(uri) }
            if (loaded == null) {
                showUnableToReadAlert()
                return@launch
            }
            val (bytes, displayName, extension) = loaded
            val valid = withContext(Dispatchers.Default) {
                if (kind == ImportKind.AUDIO) {
                    validateAudioBytes(bytes, extension)
                } else {
                    VideoBookendRenderer.decodeSampledBitmap(bytes, 64, 64)?.also { it.recycle() } != null
                }
            }
            if (!valid) {
                showUnableToReadAlert()
                return@launch
            }

            when (kind) {
                ImportKind.AUDIO -> {
                    viewModel.updateDraft {
                        it.copy(audioData = bytes, audioFileExtension = extension.ifEmpty { "m4a" })
                    }
                    viewModel.audioFileName = displayName
                    refreshAudioControls()
                    updateSummary(
                        SECTION_AUDIO,
                        displayName ?: getString(R.string.vce_bookend_audio_selected),
                    )
                    restartPreview()
                }
                ImportKind.LOGO -> {
                    viewModel.updateDraft { it.copy(logoData = bytes) }
                    viewModel.logoFileName = displayName
                    viewModel.expandedSections.add(SECTION_LOGO_SETTINGS)
                    buildControls()
                    restartPreview()
                }
                ImportKind.BACKGROUND -> {
                    viewModel.updateDraft {
                        it.copy(
                            backgroundImageData = bytes,
                            background = VideoBookendBackground.IMAGE,
                        )
                    }
                    viewModel.expandedSections.add(SECTION_BACKGROUND_SETTINGS)
                    buildControls()
                    restartPreview()
                }
            }
        }
    }

    private fun readUriAsset(uri: Uri): Triple<ByteArray, String?, String>? {
        val bytes = runCatching {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null

        val displayName = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                }
        }.getOrNull()

        val extFromName = displayName?.substringAfterLast('.', "")
            ?.filter { it.isLetterOrDigit() }
            .orEmpty()
        val extFromMime = contentResolver.getType(uri)?.let {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
        }.orEmpty()
        val ext = extFromName.ifEmpty { extFromMime }.ifEmpty { "bin" }
        return Triple(bytes, displayName, ext)
    }

    private fun validateAudioBytes(bytes: ByteArray, ext: String): Boolean {
        val temp = File(VideoCutFileManager.baseDirectory(this), "validate_${UUID.randomUUID()}.$ext")
        return try {
            temp.parentFile?.mkdirs()
            temp.writeBytes(bytes)
            val player = MediaPlayer()
            try {
                player.setDataSource(temp.absolutePath)
                player.prepare()
                player.duration > 0
            } finally {
                runCatching { player.release() }
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { temp.delete() }
        }
    }

    private fun showUnableToReadAlert() {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(R.string.vce_alert_preview_error_title)
            .setMessage(R.string.vce_bookend_unable_to_read_asset)
            .setPositiveButton(R.string.vce_action_ok, null)
            .show()
    }

    // endregion

    // region Live Preview & Synchronized Audio

    private fun restartPreview(resetTime: Boolean = true) {
        previewJob?.cancel()
        previewGeneration++
        val requestGen = previewGeneration
        val config = viewModel.draft.validated()
        if (resetTime) {
            viewModel.currentTimeSec = 0.0
        } else {
            viewModel.currentTimeSec = viewModel.currentTimeSec.coerceIn(0.0, config.duration)
        }

        val scale = min(1.0, 720.0 / max(outputWidth, outputHeight).toDouble())
        val previewW = max(2, (outputWidth * scale).roundToInt())
        val previewH = max(2, (outputHeight * scale).roundToInt())

        previewJob = lifecycleScope.launch {
            // Coalesce rapid slider/keyboard updates before rasterizing static layers.
            if (resetTime) delay(16L)
            val newRenderer = withContext(Dispatchers.Default) {
                VideoBookendRenderer(config, previewW, previewH)
            }
            if (!isActive || previewGeneration != requestGen) {
                newRenderer.release()
                return@launch
            }
            activeRenderer?.release()
            activeRenderer = newRenderer

            prepareAudioPreview(config)
            if (viewModel.isPlaying) {
                runCatching {
                    val mp = mediaPlayer
                    if (mp != null) {
                        if (resetTime) {
                            mp.seekTo(0)
                            mp.start()
                        } else if (!mp.isPlaying) {
                            val targetMs = (viewModel.currentTimeSec * 1000.0).roundToInt()
                            if (targetMs < mp.duration) {
                                mp.seekTo(targetMs)
                                mp.start()
                            }
                        }
                    }
                }
            }

            var previousMs = SystemClock.elapsedRealtime()
            while (isActive && previewGeneration == requestGen) {
                val nowMs = SystemClock.elapsedRealtime()
                val deltaSec = ((nowMs - previousMs).coerceIn(0L, 120L)) / 1000.0
                previousMs = nowMs

                if (viewModel.isPlaying && !isScrubbingPreview) {
                    viewModel.currentTimeSec += deltaSec
                    if (viewModel.currentTimeSec >= config.duration) {
                        if (viewModel.isLooping) {
                            viewModel.currentTimeSec = 0.0
                            runCatching {
                                mediaPlayer?.seekTo(0)
                                mediaPlayer?.start()
                            }
                        } else {
                            viewModel.currentTimeSec = config.duration
                            viewModel.isPlaying = false
                            updatePlayButtonAppearance()
                            runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
                        }
                    }
                }

                val t = viewModel.currentTimeSec
                val frame = renderIntoDoubleBuffer(newRenderer, t)
                if (!isActive || previewGeneration != requestGen) return@launch

                previewImageView.setImageBitmap(frame)
                updatePreviewHud(t, config.duration)
                applyPreviewAudioVolume(config, t)
                delay(33L)
            }
        }
    }

    private fun renderSingleFrameNow(timeSec: Double) {
        val renderer = activeRenderer ?: return
        val config = viewModel.draft.validated()
        lifecycleScope.launch {
            val frame = renderIntoDoubleBuffer(renderer, timeSec)
            previewImageView.setImageBitmap(frame)
            updatePreviewHud(timeSec, config.duration)
            applyPreviewAudioVolume(config, timeSec)
        }
    }

    private suspend fun renderIntoDoubleBuffer(
        renderer: VideoBookendRenderer,
        timeSec: Double,
    ): Bitmap = withContext(Dispatchers.Default) {
        val target = if (useBufferA) {
            previewBufferA = renderer.renderBitmap(timeSec, previewBufferA)
            useBufferA = false
            previewBufferA!!
        } else {
            previewBufferB = renderer.renderBitmap(timeSec, previewBufferB)
            useBufferA = true
            previewBufferB!!
        }
        target
    }

    private fun updatePreviewHud(timeSec: Double, durationSec: Double) {
        previewTimeLabel.text = "${VideoCutFormatting.shortTime(timeSec)} / ${VideoCutFormatting.shortTime(durationSec)}"
        if (!isScrubbingPreview && durationSec > 0.0) {
            previewScrubber.progress = ((timeSec / durationSec) * 1000.0).roundToInt().coerceIn(0, 1000)
        }
    }

    private suspend fun prepareAudioPreview(config: VideoBookendConfiguration) {
        val data = config.audioData
        if (data == null || data.isEmpty()) {
            releaseAudioPlayer()
            return
        }
        val audioHash = data.contentHashCode()
        if (viewModel.retainedAudioPlayer != null && viewModel.retainedAudioHash == audioHash) {
            return
        }
        releaseAudioPlayer()
        val ext = config.audioFileExtension.filter { it.isLetterOrDigit() }.ifEmpty { "m4a" }
        val file = withContext(Dispatchers.IO) {
            val dir = VideoCutFileManager.baseDirectory(this@VideoBookendEditorActivity)
            dir.mkdirs()
            File(dir, "bookend_preview_audio_${UUID.randomUUID()}.$ext").apply {
                writeBytes(data)
            }
        }
        viewModel.retainedAudioFile = file
        viewModel.retainedAudioHash = audioHash
        runCatching {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                val initialGain = if (config.audioFadeIn > 0.0) 0f else config.audioVolume.toFloat()
                setVolume(initialGain, initialGain)
            }
        }
    }

    private fun applyPreviewAudioVolume(config: VideoBookendConfiguration, timeSec: Double) {
        val mp = mediaPlayer ?: return
        runCatching {
            val mpDurSec = (mp.duration / 1000.0).coerceAtLeast(0.01)
            val effectiveDur = min(config.duration, mpDurSec)
            if (timeSec >= effectiveDur) {
                mp.setVolume(0f, 0f)
                if (mp.isPlaying) mp.pause()
                return
            }
            val fadeIn = if (config.audioFadeIn > 0.0) min(1.0, timeSec / config.audioFadeIn) else 1.0
            val fadeOut = if (config.audioFadeOut > 0.0) min(1.0, (effectiveDur - timeSec) / config.audioFadeOut) else 1.0
            val vol = (config.audioVolume * max(0.0, min(fadeIn, fadeOut))).toFloat().coerceIn(0f, 1f)
            mp.setVolume(vol, vol)
        }
    }

    private fun stopPreviewLoop(pauseAudio: Boolean = true) {
        previewJob?.cancel()
        previewJob = null
        if (pauseAudio) {
            runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        }
    }

    private fun releaseAudioPlayer() {
        viewModel.releaseRetainedAudio()
    }

    private fun cancelThumbnailJobs() {
        thumbnailJobs.forEach { it.cancel() }
        thumbnailJobs.clear()
        activeAnimDrawables.forEach { it.stop() }
        activeAnimDrawables.clear()
    }

    // endregion

    // region Helpers

    private fun revealFocusedField(field: View) {
        field.post {
            val rect = Rect(0, -dp(16), field.width, field.height + dp(16))
            field.requestRectangleOnScreen(rect, false)
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun createStarLogoPlaceholderBytes(): ByteArray {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val drawable = ContextCompat.getDrawable(this, R.drawable.vce_ic_plus_circle)?.mutate()
        drawable?.setTint(accentColor())
        drawable?.setBounds(4, 4, size - 4, size - 4)
        drawable?.draw(canvas)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun accentColor(): Int = ContextCompat.getColor(this, R.color.vce_accent_yellow)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun MutableSet<String>.insertIfAbsent(value: String) {
        add(value)
    }

    internal sealed interface EditorResult {
        data class Saved(val configuration: VideoBookendConfiguration) : EditorResult
        data object Removed : EditorResult
        data object Cancelled : EditorResult
    }

    companion object {
        private const val EXTRA_IS_INTRO = "extra_bookend_is_intro"
        private const val EXTRA_INPUT_TOKEN = "extra_bookend_input_token"
        private const val EXTRA_OUTPUT_WIDTH = "extra_bookend_output_width"
        private const val EXTRA_OUTPUT_HEIGHT = "extra_bookend_output_height"
        private const val EXTRA_RESULT_TOKEN = "extra_bookend_result_token"
        private const val EXTRA_RESULT_REMOVED = "extra_bookend_result_removed"

        private const val SECTION_TEMPLATE = "Template"
        private const val SECTION_LOGO_SETTINGS = "LogoSettings"
        private const val SECTION_TITLE_STYLE = "TitleStyle"
        private const val SECTION_SUBTITLE_STYLE = "SubtitleStyle"
        private const val SECTION_BACKGROUND = "Background"
        private const val SECTION_BACKGROUND_SETTINGS = "BackgroundSettings"
        private const val SECTION_THEME_COLORS = "ThemeColors"
        private const val SECTION_CUSTOM_COLORS = "CustomColors"
        private const val SECTION_LAYOUT = "Layout"
        private const val SECTION_ENTRANCE = "Entrance"
        private const val SECTION_EXIT = "Exit"
        private const val SECTION_AUDIO = "Audio"

        internal fun createIntent(
            context: Context,
            isIntro: Boolean,
            configuration: VideoBookendConfiguration?,
            outputWidth: Int,
            outputHeight: Int,
        ): Intent = Intent(context, VideoBookendEditorActivity::class.java).apply {
            putExtra(EXTRA_IS_INTRO, isIntro)
            putExtra(EXTRA_OUTPUT_WIDTH, outputWidth)
            putExtra(EXTRA_OUTPUT_HEIGHT, outputHeight)
            if (configuration != null) {
                putExtra(EXTRA_INPUT_TOKEN, BookendTransferStore.write(context, configuration))
            }
        }

        internal fun parseResult(context: Context, resultCode: Int, data: Intent?): EditorResult {
            if (resultCode != Activity.RESULT_OK || data == null) return EditorResult.Cancelled
            if (data.getBooleanExtra(EXTRA_RESULT_REMOVED, false)) return EditorResult.Removed
            val token = data.getStringExtra(EXTRA_RESULT_TOKEN) ?: return EditorResult.Cancelled
            val parsed = BookendTransferStore.consume(context, token) ?: return EditorResult.Cancelled
            return EditorResult.Saved(parsed)
        }
    }
}
