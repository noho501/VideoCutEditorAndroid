package com.github.noho501.videocuteditor.timeline

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.validation.VideoCutFormatting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive video timeline with lazy-loaded thumbnails, pinch-to-zoom, centered playhead,
 * cut selection, and inline start/end trim handles.
 */
class VideoTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    enum class Interaction {
        IDLE,
        USER_SCRUBBING,
        DRAGGING_START_HANDLE,
        DRAGGING_END_HANDLE,
    }

    private val density = resources.displayMetrics.density

    var cuts: List<VideoCut> = emptyList()
        set(value) {
            field = value.toList()
            overlayView.cuts = field
        }

    var cutNumberOffset: Int = 0
        set(value) {
            field = value
            overlayView.cutNumberOffset = value
        }

    /** Automatically selects the cut under the centered playhead while scrubbing. */
    var automaticallySelectsCutsWhileScrubbing: Boolean = false

    var selectedCutIndex: Int? = null
        set(value) {
            val changed = field != value
            field = value
            overlayView.selectedIndex = value
            if (changed) {
                onSelectionChanged?.invoke(value)
            }
        }

    var currentTime: Double = 0.0
        private set

    var pointsPerSecond: Float = DEFAULT_DP_PER_SECOND
        private set

    var interaction: Interaction = Interaction.IDLE
        private set

    val minimumPointsPerSecond: Float = MIN_DP_PER_SECOND
    val maximumPointsPerSecond: Float = MAX_DP_PER_SECOND
    val canZoomIn: Boolean get() = pointsPerSecond < maximumPointsPerSecond
    val canZoomOut: Boolean get() = pointsPerSecond > minimumPointsPerSecond

    var onSeekRequested: ((Double) -> Unit)? = null
    var onFinalSeekRequested: ((Double) -> Unit)? = null
    var onCurrentTimeChanged: ((Double) -> Unit)? = null
    var onScrubbingChanged: ((Boolean) -> Unit)? = null
    var onSelectionChanged: ((Int?) -> Unit)? = null
    var onSelectedCutChanged: ((Int) -> Unit)? = null
    var onSelectedCutUpdated: ((VideoCut) -> Unit)? = null
    var onInteractionChanged: ((Interaction) -> Unit)? = null
    var onZoomChanged: ((Float) -> Unit)? = null

    private val pixelsPerSecond: Float
        get() = pointsPerSecond * density

    private val thumbnailWidthPx: Float
        get() = pixelsPerSecond * 3f

    private var duration: Double = 1.0
    private var thumbnailProvider: TimelineThumbnailProvider? = null
    private var timelineScope: CoroutineScope? = null

    private val timeBubble: TextView
    private val scrollView: TimelineScrollView
    private val scrollContainer: FrameLayout
    private val contentView: FrameLayout
    private var introView: View? = null
    private var outroView: View? = null
    private val bookendWidthPx: Int = (56f * density).roundToInt()
    private var leftInsetPx: Int = 0
    private var rightInsetPx: Int = 0
    private val thumbnailsView: FrameLayout
    private val overlayView: CutOverlayView
    private val playheadView: View
    private val scaleGestureDetector: ScaleGestureDetector

    private val thumbnailViews = mutableMapOf<Int, ImageView>()
    private val thumbnailJobs = mutableMapOf<Int, Job>()

    private var coordinateSpace = TimelineCoordinateSpace(1.0, DEFAULT_DP_PER_SECOND * density, 1f)
    private var isApplyingProgrammaticScroll = false
    private var hasPerformedInitialLayout = false
    private var isTouchingTimeline = false
    private var isFlinging = false
    private var lastObservedScrollX = 0
    private var lastScrubPreviewUpdateMs = 0L
    private var visibleThumbnailRange: IntRange? = null
    private var thumbnailLayoutHeight = 0
    private var thumbnailLayoutWidthPx = 0f
    private var pendingThumbnailRefresh = false
    private var pendingScrollSync = false
    private val loadedThumbnailIndices = mutableSetOf<Int>()

    private val flingMonitorRunnable = object : Runnable {
        override fun run() {
            val currentScrollX = scrollView.scrollX
            if (currentScrollX != lastObservedScrollX) {
                lastObservedScrollX = currentScrollX
                postOnAnimationDelayed(this, FLING_CHECK_INTERVAL_MS)
            } else {
                isFlinging = false
                finishScrubbing()
            }
        }
    }

    init {
        clipChildren = false
        clipToBoundsCompat()

        scrollContainer = FrameLayout(context)
        contentView = FrameLayout(context)
        thumbnailsView = FrameLayout(context)
        overlayView = CutOverlayView(context)

        contentView.addView(thumbnailsView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentView.addView(overlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrollContainer.addView(contentView, LayoutParams(1, LayoutParams.MATCH_PARENT))

        scrollView = TimelineScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_ALWAYS
            isFillViewport = false
            addView(scrollContainer, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
            setOnScrollChangeListener { _, scrollX, _, _, _ ->
                handleScrollChanged(scrollX)
            }
            onTouchDown = {
                isTouchingTimeline = true
                if (isFlinging) {
                    stopFlingMomentum()
                    beginScrubbing()
                }
            }
            onTouchMove = {
                if (interaction == Interaction.IDLE) {
                    beginScrubbing()
                }
            }
            onTouchUpOrCancel = {
                isTouchingTimeline = false
                if (interaction == Interaction.USER_SCRUBBING) {
                    isFlinging = true
                    lastObservedScrollX = scrollX
                    removeCallbacks(flingMonitorRunnable)
                    postOnAnimationDelayed(flingMonitorRunnable, FLING_CHECK_INTERVAL_MS)
                }
            }
        }

        val trackTopPx = (23f * density).roundToInt()
        addView(
            scrollView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                topMargin = trackTopPx
            }
        )

        playheadView = View(context).apply {
            setBackgroundColor(Color.WHITE)
            elevation = 4f * density
            isClickable = false
            isFocusable = false
        }
        addView(
            playheadView,
            LayoutParams((2f * density).roundToInt().coerceAtLeast(2), LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (20f * density).roundToInt()
            }
        )

        timeBubble = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.argb(245, 28, 32, 36))
                cornerRadius = 6f * density
                setStroke((1f * density).roundToInt().coerceAtLeast(1), Color.argb(70, 255, 255, 255))
            }
        }
        addView(
            timeBubble,
            LayoutParams((70f * density).roundToInt(), (20f * density).roundToInt()).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
        )

        scaleGestureDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    setPointsPerSecond(pointsPerSecond * detector.scaleFactor)
                    return true
                }
            }
        )

        configureOverlay()
        updateTimeBubble()
    }

    /**
     * Attaches optional Intro and Outro views adjacent to the video track in the same
     * scrolling coordinate space without shifting source video timestamps (t = 0 stays centered).
     */
    fun setBookendViews(intro: View?, outro: View?) {
        introView?.let { scrollContainer.removeView(it) }
        outroView?.let { scrollContainer.removeView(it) }
        introView = intro
        outroView = outro
        intro?.let { scrollContainer.addView(it, LayoutParams(bookendWidthPx, LayoutParams.MATCH_PARENT)) }
        outro?.let { scrollContainer.addView(it, LayoutParams(bookendWidthPx, LayoutParams.MATCH_PARENT)) }
        updateTimelineDimensions()
        pendingScrollSync = true
        pendingThumbnailRefresh = true
        post {
            setCurrentTime(currentTime, animated = false)
            ensureThumbnailsLoaded()
        }
    }

    /** Binds a source video URI and duration (seconds) to this timeline. */
    fun bindVideo(videoUri: Uri, durationSec: Double) {
        releaseThumbnailEngine()
        duration = max(durationSec, 0.1)
        overlayView.duration = duration
        timelineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        thumbnailProvider = TimelineThumbnailProvider(context, videoUri)
        hasPerformedInitialLayout = false
        visibleThumbnailRange = null
        pendingScrollSync = true
        pendingThumbnailRefresh = true
        updateTimelineDimensions()
        setCurrentTime(currentTime, animated = false)
        updateVisibleThumbnails()
        post {
            setCurrentTime(currentTime, animated = false)
            ensureThumbnailsLoaded()
        }
    }

    fun setCurrentTime(time: Double, animated: Boolean = false) {
        currentTime = time.coerceIn(0.0, duration)
        updateTimeBubble()
        if (width <= 0) return

        val leadingExtra = leftInsetPx - coordinateSpace.horizontalInset.roundToInt()
        val targetScrollX = (coordinateSpace.xPosition(currentTime) + leadingExtra).roundToInt()
        isApplyingProgrammaticScroll = true
        if (animated) {
            scrollView.smoothScrollTo(targetScrollX, 0)
        } else {
            scrollView.scrollTo(targetScrollX, 0)
        }
        isApplyingProgrammaticScroll = false
        updateVisibleThumbnails()
    }

    fun updatePlayhead(currentTime: Double) {
        if (interaction != Interaction.IDLE || isTouchingTimeline || isFlinging) return
        setCurrentTime(currentTime, animated = false)
    }

    fun zoomIn() {
        setPointsPerSecond(min(maximumPointsPerSecond, pointsPerSecond * 1.5f))
    }

    fun zoomOut() {
        setPointsPerSecond(max(minimumPointsPerSecond, pointsPerSecond / 1.5f))
    }

    fun scrollToCut(index: Int, animated: Boolean) {
        val cut = cuts.getOrNull(index) ?: return
        stopFlingMomentum()
        if (interaction == Interaction.USER_SCRUBBING) {
            isTouchingTimeline = false
            isFlinging = false
            finishScrubbing()
        }
        selectedCutIndex = index
        setCurrentTime(cut.startTime, animated = animated)
    }

    fun updateCut(index: Int, cut: VideoCut) {
        if (index !in cuts.indices) return
        val mutable = cuts.toMutableList()
        mutable[index] = cut
        cuts = mutable
    }

    fun cancelThumbnailLoading() {
        thumbnailJobs.values.forEach { it.cancel() }
        thumbnailJobs.clear()
        // Keep already-decoded thumbnail views so returning from another screen does not flash blank;
        // remove only placeholder tiles that have not finished decoding yet.
        val iterator = thumbnailViews.entries.iterator()
        while (iterator.hasNext()) {
            val (index, imageView) = iterator.next()
            if (index !in loadedThumbnailIndices) {
                thumbnailsView.removeView(imageView)
                iterator.remove()
            }
        }
        visibleThumbnailRange = null
        pendingThumbnailRefresh = true
        thumbnailProvider?.cancelPendingRequests()
    }

    /**
     * Ensures all visible thumbnail tiles are populated whenever this timeline is shown on screen.
     * Safe to call repeatedly from Activity/Fragment lifecycle callbacks or layout passes.
     */
    fun ensureThumbnailsLoaded(force: Boolean = false) {
        if (force) {
            visibleThumbnailRange = null
        }
        updateVisibleThumbnails(force = force)
    }

    /**
     * Clears any transient touch, fling, or scrubbing flags so backgrounding or child-consumed
     * gestures can never leave playhead updates or thumbnail loading blocked.
     */
    fun resetTransientInteractionState() {
        removeCallbacks(flingMonitorRunnable)
        isTouchingTimeline = false
        isFlinging = false
        val previous = interaction
        if (previous != Interaction.IDLE) {
            interaction = Interaction.IDLE
            onInteractionChanged?.invoke(Interaction.IDLE)
            if (previous == Interaction.USER_SCRUBBING) {
                onScrubbingChanged?.invoke(false)
            }
        }
    }

    fun release() {
        resetTransientInteractionState()
        releaseThumbnailEngine()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pendingThumbnailRefresh = true
        post { ensureThumbnailsLoaded() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        resetTransientInteractionState()
        clearAllThumbnailViews()
        thumbnailProvider?.cancelPendingRequests()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            pendingThumbnailRefresh = true
            post { ensureThumbnailsLoaded() }
        } else {
            resetTransientInteractionState()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE && isShown) {
            pendingThumbnailRefresh = true
            post { ensureThumbnailsLoaded() }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (width <= 0 || height <= 0) return
        if (pendingScrollSync && scrollContainer.width > 0) {
            pendingScrollSync = false
            post { setCurrentTime(currentTime, animated = false) }
        }
        if (thumbnailProvider != null &&
            isShown &&
            windowVisibility == View.VISIBLE &&
            scrollView.width > 0 &&
            thumbnailsView.height > 0 &&
            (pendingThumbnailRefresh || thumbnailViews.isEmpty())
        ) {
            pendingThumbnailRefresh = false
            post { updateVisibleThumbnails() }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val widthChanged = w != oldw
        updateTimelineDimensions()
        if (!hasPerformedInitialLayout || widthChanged) {
            hasPerformedInitialLayout = true
            post { setCurrentTime(currentTime, animated = false) }
        }
        post { ensureThumbnailsLoaded() }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            isTouchingTimeline = true
        }
        scaleGestureDetector.onTouchEvent(ev)
        val handled = if (scaleGestureDetector.isInProgress) {
            true
        } else {
            super.dispatchTouchEvent(ev)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            isTouchingTimeline = false
            // If a child (e.g. Intro/Outro button or CutOverlayView) consumed ACTION_UP after
            // TimelineScrollView interrupted a fling on ACTION_DOWN, settle scrubbing cleanly.
            if (interaction == Interaction.USER_SCRUBBING && !isFlinging) {
                finishScrubbing()
            }
        }
        return handled
    }

    private fun configureOverlay() {
        overlayView.shouldReceiveEditingTouch = {
            interaction != Interaction.USER_SCRUBBING && !isFlinging
        }
        overlayView.duration = duration
        overlayView.pixelsPerSecond = pixelsPerSecond
        overlayView.onSelectCut = { index ->
            selectedCutIndex = index
            onSelectedCutChanged?.invoke(index)
        }
        overlayView.onUpdateSelectedCut = { cut, handle ->
            val index = selectedCutIndex
            if (index != null && index in cuts.indices) {
                val mutable = cuts.toMutableList()
                mutable[index] = cut
                cuts = mutable
                onSelectedCutUpdated?.invoke(cut)

                val edgeTime = if (handle == CutOverlayView.Handle.START) cut.startTime else cut.endTime
                currentTime = edgeTime
                updateTimeBubble()
                onCurrentTimeChanged?.invoke(edgeTime)
                onSeekRequested?.invoke(edgeTime)
            }
        }
        overlayView.onHandleDragStateChanged = { handle, isDragging ->
            interaction = if (isDragging) {
                if (handle == CutOverlayView.Handle.START) {
                    Interaction.DRAGGING_START_HANDLE
                } else {
                    Interaction.DRAGGING_END_HANDLE
                }
            } else {
                Interaction.IDLE
            }
            if (!isDragging) {
                onFinalSeekRequested?.invoke(currentTime)
            }
            onInteractionChanged?.invoke(interaction)
        }
    }

    private fun setPointsPerSecond(value: Float) {
        val preservedTime = currentTime
        pointsPerSecond = value.coerceIn(minimumPointsPerSecond, maximumPointsPerSecond)
        overlayView.pixelsPerSecond = pixelsPerSecond
        updateTimelineDimensions()
        setCurrentTime(preservedTime, animated = false)
        onZoomChanged?.invoke(pointsPerSecond)
    }

    private fun updateTimelineDimensions() {
        val viewportWidth = max(1, width).toFloat()
        coordinateSpace = TimelineCoordinateSpace(
            duration = duration,
            pixelsPerSecond = pixelsPerSecond,
            viewportWidth = viewportWidth,
        )
        val baseInsetPx = coordinateSpace.horizontalInset.roundToInt()
        leftInsetPx = max(baseInsetPx, if (introView != null) bookendWidthPx else 0)
        rightInsetPx = max(baseInsetPx, if (outroView != null) bookendWidthPx else 0)
        val contentWidthPx = coordinateSpace.contentWidth.roundToInt().coerceAtLeast(1)

        val contentLp = (contentView.layoutParams as LayoutParams).apply {
            width = contentWidthPx
            height = LayoutParams.MATCH_PARENT
            leftMargin = leftInsetPx
            rightMargin = rightInsetPx
        }
        contentView.layoutParams = contentLp

        introView?.let { view ->
            view.layoutParams = LayoutParams(bookendWidthPx, LayoutParams.MATCH_PARENT).apply {
                leftMargin = (leftInsetPx - bookendWidthPx).coerceAtLeast(0)
            }
        }
        outroView?.let { view ->
            view.layoutParams = LayoutParams(bookendWidthPx, LayoutParams.MATCH_PARENT).apply {
                leftMargin = leftInsetPx + contentWidthPx
            }
        }

        scrollContainer.layoutParams = LayoutParams(
            leftInsetPx + contentWidthPx + rightInsetPx,
            LayoutParams.MATCH_PARENT,
        )
        overlayView.invalidate()
    }

    private fun beginScrubbing() {
        isApplyingProgrammaticScroll = false
        lastScrubPreviewUpdateMs = 0L
        if (interaction == Interaction.USER_SCRUBBING) return
        interaction = Interaction.USER_SCRUBBING
        onInteractionChanged?.invoke(interaction)
        onScrubbingChanged?.invoke(true)
    }

    private fun handleScrollChanged(scrollX: Int) {
        updateVisibleThumbnails()
        if (isApplyingProgrammaticScroll || interaction != Interaction.USER_SCRUBBING) return

        val leadingExtra = leftInsetPx - coordinateSpace.horizontalInset.roundToInt()
        currentTime = coordinateSpace.timeForXPosition((scrollX - leadingExtra).toFloat())
        selectCutUnderPlayheadIfNeeded()
        updateTimeBubble()

        // Throttle video seek callbacks to 30 Hz to keep scrolling fluid.
        val nowMs = SystemClock.uptimeMillis()
        if (nowMs - lastScrubPreviewUpdateMs >= SCRUB_UPDATE_INTERVAL_MS) {
            lastScrubPreviewUpdateMs = nowMs
            onCurrentTimeChanged?.invoke(currentTime)
            onSeekRequested?.invoke(currentTime)
        }
    }

    private fun finishScrubbing() {
        if (interaction != Interaction.USER_SCRUBBING || isTouchingTimeline || isFlinging) return
        val leadingExtra = leftInsetPx - coordinateSpace.horizontalInset.roundToInt()
        currentTime = coordinateSpace.timeForXPosition((scrollView.scrollX - leadingExtra).toFloat())
        selectCutUnderPlayheadIfNeeded()
        interaction = Interaction.IDLE
        onInteractionChanged?.invoke(interaction)
        onCurrentTimeChanged?.invoke(currentTime)
        onFinalSeekRequested?.invoke(currentTime)
        onScrubbingChanged?.invoke(false)
    }

    private fun stopFlingMomentum() {
        removeCallbacks(flingMonitorRunnable)
        isFlinging = false
        scrollView.smoothScrollBy(0, 0)
    }

    private fun selectCutUnderPlayheadIfNeeded() {
        if (!automaticallySelectsCutsWhileScrubbing) return
        // Keep the active cut stable when overlapping ranges cover the playhead.
        val currentIdx = selectedCutIndex
        if (currentIdx != null && currentIdx in cuts.indices) {
            val active = cuts[currentIdx]
            if (currentTime >= active.startTime && currentTime < active.endTime) return
        }
        val nextIdx = cuts.indexOfFirst { currentTime >= it.startTime && currentTime < it.endTime }
            .takeIf { it >= 0 }
        if (selectedCutIndex != nextIdx) {
            selectedCutIndex = nextIdx
        }
    }

    private fun updateTimeBubble() {
        val formatted = VideoCutFormatting.preciseTime(currentTime)
        if (timeBubble.text != formatted) {
            timeBubble.text = formatted
        }
    }

    private fun updateVisibleThumbnails(force: Boolean = false) {
        val scope = timelineScope
        val provider = thumbnailProvider
        if (scope == null || provider == null) return
        if (!isAttachedToWindow || !isShown || windowVisibility != View.VISIBLE) {
            pendingThumbnailRefresh = true
            return
        }

        val viewportWidth = scrollView.width.toFloat()
        val trackHeight = thumbnailsView.height
        val contentWidth = coordinateSpace.contentWidth
        val tileWidth = thumbnailWidthPx
        if (viewportWidth <= 0f || trackHeight <= 0 || contentWidth <= 0f || tileWidth <= 0f) {
            pendingThumbnailRefresh = true
            return
        }
        pendingThumbnailRefresh = false

        val inset = leftInsetPx.toFloat()
        val visibleMinX = max(0f, scrollView.scrollX - inset)
        val visibleMaxX = min(contentWidth, scrollView.scrollX - inset + viewportWidth)
        val firstIndex = max(0, floor(visibleMinX / tileWidth).toInt() - THUMBNAIL_BUFFER_TILES)
        val lastIndex = max(firstIndex, ceil(visibleMaxX / tileWidth).toInt() + THUMBNAIL_BUFFER_TILES)
        val range = firstIndex..lastIndex

        val layoutChanged = thumbnailLayoutHeight != trackHeight || thumbnailLayoutWidthPx != tileWidth
        val hasMissingVisibleTiles = range.any { index ->
            val x = index * tileWidth
            x < contentWidth &&
                (!thumbnailViews.containsKey(index) ||
                    (index !in loadedThumbnailIndices && !thumbnailJobs.containsKey(index)))
        }
        if (!force && !layoutChanged && visibleThumbnailRange == range && !hasMissingVisibleTiles) return
        visibleThumbnailRange = range
        thumbnailLayoutHeight = trackHeight
        thumbnailLayoutWidthPx = tileWidth

        if (layoutChanged) {
            for ((index, imageView) in thumbnailViews) {
                val x = index * tileWidth
                val w = max(0f, min(tileWidth, contentWidth - x))
                imageView.layoutParams = LayoutParams(w.roundToInt(), trackHeight).apply {
                    leftMargin = x.roundToInt()
                }
            }
        }

        val iterator = thumbnailViews.entries.iterator()
        while (iterator.hasNext()) {
            val (index, imageView) = iterator.next()
            if (index !in range) {
                thumbnailsView.removeView(imageView)
                iterator.remove()
                loadedThumbnailIndices.remove(index)
                thumbnailJobs.remove(index)?.cancel()
            }
        }

        for (index in range) {
            val x = index * tileWidth
            if (x >= contentWidth) continue

            val existingView = thumbnailViews[index]
            if (existingView != null && (index in loadedThumbnailIndices || thumbnailJobs.containsKey(index))) {
                continue
            }

            val w = min(tileWidth, contentWidth - x)
            val imageView = existingView ?: ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#1A2329"))
            }.also { created ->
                val lp = LayoutParams(w.roundToInt().coerceAtLeast(1), trackHeight).apply {
                    leftMargin = x.roundToInt()
                }
                thumbnailsView.addView(created, lp)
                thumbnailViews[index] = created
            }

            val sampleTime = min(
                max(0.0, duration - 1.0 / 30.0),
                coordinateSpace.timeForXPosition(x + w / 2f),
            )
            val cacheKey = (sampleTime * 10.0).roundToInt()
            thumbnailJobs[index] = scope.launch {
                try {
                    val bitmap = provider.thumbnail(sampleTime, cacheKey)
                    if (thumbnailViews[index] === imageView && bitmap != null && !bitmap.isRecycled) {
                        imageView.setImageBitmap(bitmap)
                        loadedThumbnailIndices.add(index)
                    }
                } finally {
                    thumbnailJobs.remove(index)
                }
            }
        }
    }

    private fun clearAllThumbnailViews() {
        thumbnailJobs.values.forEach { it.cancel() }
        thumbnailJobs.clear()
        thumbnailViews.values.forEach { thumbnailsView.removeView(it) }
        thumbnailViews.clear()
        loadedThumbnailIndices.clear()
        visibleThumbnailRange = null
    }

    private fun releaseThumbnailEngine() {
        clearAllThumbnailViews()
        timelineScope?.cancel()
        timelineScope = null
        thumbnailProvider?.release()
        thumbnailProvider = null
    }

    private fun clipToBoundsCompat() {
        clipToPadding = false
    }

    private class TimelineScrollView(context: Context) : HorizontalScrollView(context) {
        var onTouchDown: (() -> Unit)? = null
        var onTouchMove: (() -> Unit)? = null
        var onTouchUpOrCancel: (() -> Unit)? = null

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                onTouchDown?.invoke()
            }
            return super.onInterceptTouchEvent(ev)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> onTouchDown?.invoke()
                MotionEvent.ACTION_MOVE -> onTouchMove?.invoke()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onTouchUpOrCancel?.invoke()
            }
            return super.onTouchEvent(ev)
        }
    }

    companion object {
        private const val MIN_DP_PER_SECOND = 6f
        private const val DEFAULT_DP_PER_SECOND = 24f
        private const val MAX_DP_PER_SECOND = 96f
        private const val THUMBNAIL_BUFFER_TILES = 2
        private const val SCRUB_UPDATE_INTERVAL_MS = 33L
        private const val FLING_CHECK_INTERVAL_MS = 24L
    }
}
