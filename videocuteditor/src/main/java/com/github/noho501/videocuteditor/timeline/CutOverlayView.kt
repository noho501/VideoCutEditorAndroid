package com.github.noho501.videocuteditor.timeline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.github.noho501.videocuteditor.model.VideoCut
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Renders cut regions, dimmed gaps, labels, and interactive start/end trim handles
 * on top of the timeline thumbnail strip.
 */
internal class CutOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    enum class Handle { START, END }

    var cuts: List<VideoCut> = emptyList()
        set(value) {
            field = value.toList()
            invalidate()
        }

    var cutNumberOffset: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    var duration: Double = 1.0
        set(value) {
            field = max(value, 0.1)
            invalidate()
        }

    var pixelsPerSecond: Float = 24f * resources.displayMetrics.density
        set(value) {
            field = max(value, 0.001f)
            invalidate()
        }

    var selectedIndex: Int? = null
        set(value) {
            field = value
            invalidate()
        }

    /** Returning false keeps a touch on timeline scrolling instead of starting a trim. */
    var shouldReceiveEditingTouch: (() -> Boolean)? = null
    var onSelectCut: ((Int) -> Unit)? = null
    var onUpdateSelectedCut: ((VideoCut, Handle) -> Unit)? = null
    var onHandleDragStateChanged: ((Handle, Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val yellowColor = Color.parseColor("#FFD60A")
    private val dimmedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val handleBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = yellowColor
        style = Paint.Style.FILL
    }
    private val handleGripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    private val tempRect = RectF()
    private val badgeRect = RectF()

    private var activeHandle: Handle? = null
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastTouchX: Float = 0f
    private var movedBeyondSlop: Boolean = false
    private var trackingTap: Boolean = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth <= 0f || viewHeight <= 0f) return

        drawDimmedGaps(canvas, viewWidth, viewHeight)
        drawCutFramesAndBadges(canvas, viewHeight)
        drawSelectedHandles(canvas, viewHeight)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (shouldReceiveEditingTouch?.invoke() == false) return false
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                movedBeyondSlop = false
                trackingTap = false

                val handle = hitTestSelectedHandle(event.x)
                if (handle != null) {
                    activeHandle = handle
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onHandleDragStateChanged?.invoke(handle, true)
                    return true
                }

                // Only track taps if the touch begins near a cut so empty drags go straight to scrolling.
                if (findTappedCutIndex(event.x, event.y) != null) {
                    trackingTap = true
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val handle = activeHandle
                if (handle != null) {
                    val deltaX = event.x - lastTouchX
                    lastTouchX = event.x
                    applyHandleDelta(handle, deltaX)
                    return true
                }
                if (trackingTap) {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (dx > touchSlop || dy > touchSlop) {
                        movedBeyondSlop = true
                        trackingTap = false
                        // Yield to parent horizontal scrolling once touch becomes a drag.
                        return false
                    }
                    return true
                }
                return false
            }

            MotionEvent.ACTION_UP -> {
                val handle = activeHandle
                if (handle != null) {
                    finishHandleDrag(handle)
                    return true
                }
                if (trackingTap && !movedBeyondSlop) {
                    trackingTap = false
                    val index = findTappedCutIndex(event.x, event.y)
                    if (index != null) {
                        performClick()
                        onSelectCut?.invoke(index)
                    }
                    return true
                }
                trackingTap = false
                return false
            }

            MotionEvent.ACTION_CANCEL -> {
                activeHandle?.let { finishHandleDrag(it) }
                trackingTap = false
                return false
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun drawDimmedGaps(canvas: Canvas, viewWidth: Float, viewHeight: Float) {
        // Dim only gaps outside cuts; preserve full thumbnail contrast inside every cut.
        var cursor = 0f
        for (cut in cuts.sortedBy { it.startTime }) {
            val left = (cut.startTime * pixelsPerSecond).toFloat()
            val right = max(left + 2f * density, (cut.endTime * pixelsPerSecond).toFloat())
            if (left > cursor) {
                canvas.drawRect(cursor, 0f, left, viewHeight, dimmedPaint)
            }
            cursor = max(cursor, right)
        }
        if (cursor < viewWidth) {
            canvas.drawRect(cursor, 0f, viewWidth, viewHeight, dimmedPaint)
        }
    }

    private fun drawCutFramesAndBadges(canvas: Canvas, viewHeight: Float) {
        val cornerRadius = 5f * density
        val badgeRadius = 4f * density
        val minWidthFullLabel = 88f * density
        val minWidthShortLabel = 25f * density
        val maxBadgeWidth = 78f * density
        val badgeHeight = 18f * density
        val badgeTop = 6f * density
        val badgeInset = 5f * density

        cuts.forEachIndexed { index, cut ->
            val isSelected = index == selectedIndex
            computeCutRect(cut, viewHeight, tempRect)

            borderPaint.color = if (isSelected) yellowColor else Color.WHITE
            borderPaint.strokeWidth = (if (isSelected) 3f else 1.5f) * density
            canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, borderPaint)

            val cutWidth = tempRect.width()
            if (cutWidth >= minWidthShortLabel) {
                val number = index + cutNumberOffset + 1
                val label = if (cutWidth >= minWidthFullLabel) {
                    String.format(Locale.US, "%d. [%.1fs]", number, cut.duration)
                } else {
                    number.toString()
                }
                val badgeWidth = min(maxBadgeWidth, max(0f, cutWidth - 2f * badgeInset))
                badgeRect.set(
                    tempRect.left + badgeInset,
                    badgeTop,
                    tempRect.left + badgeInset + badgeWidth,
                    badgeTop + badgeHeight,
                )
                badgeBgPaint.color = if (isSelected) yellowColor else Color.argb(191, 0, 0, 0)
                canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgeBgPaint)

                badgeTextPaint.color = if (isSelected) Color.BLACK else Color.WHITE
                val textY = badgeRect.centerY() - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
                canvas.drawText(label, badgeRect.centerX(), textY, badgeTextPaint)
            }
        }
    }

    private fun drawSelectedHandles(canvas: Canvas, viewHeight: Float) {
        val index = selectedIndex ?: return
        val cut = cuts.getOrNull(index) ?: return
        computeCutRect(cut, viewHeight, tempRect)

        drawSingleHandle(canvas, tempRect.left, viewHeight)
        drawSingleHandle(canvas, tempRect.right, viewHeight)
    }

    private fun drawSingleHandle(canvas: Canvas, centerX: Float, viewHeight: Float) {
        val barHalfWidth = 5f * density
        val barCorner = 2.5f * density
        val verticalInset = 2f * density
        badgeRect.set(
            centerX - barHalfWidth,
            verticalInset,
            centerX + barHalfWidth,
            viewHeight - verticalInset,
        )
        canvas.drawRoundRect(badgeRect, barCorner, barCorner, handleBarPaint)

        val gripHalfWidth = 1f * density
        val gripHalfHeight = 9f * density
        val midY = viewHeight / 2f
        badgeRect.set(
            centerX - gripHalfWidth,
            midY - gripHalfHeight,
            centerX + gripHalfWidth,
            midY + gripHalfHeight,
        )
        canvas.drawRoundRect(badgeRect, gripHalfWidth, gripHalfWidth, handleGripPaint)
    }

    private fun hitTestSelectedHandle(x: Float): Handle? {
        val index = selectedIndex ?: return null
        val cut = cuts.getOrNull(index) ?: return null
        computeCutRect(cut, height.toFloat(), tempRect)

        val halfHit = 22f * density
        val distStart = abs(x - tempRect.left)
        val distEnd = abs(x - tempRect.right)
        return when {
            distStart <= halfHit && distEnd <= halfHit -> {
                if (distStart <= distEnd) Handle.START else Handle.END
            }
            distStart <= halfHit -> Handle.START
            distEnd <= halfHit -> Handle.END
            else -> null
        }
    }

    private fun findTappedCutIndex(x: Float, y: Float): Int? {
        val padX = 6f * density
        val padY = 8f * density
        val viewHeight = height.toFloat()
        return cuts.indexOfFirst { cut ->
            computeCutRect(cut, viewHeight, tempRect)
            x >= tempRect.left - padX &&
                x <= tempRect.right + padX &&
                y >= tempRect.top - padY &&
                y <= tempRect.bottom + padY
        }.takeIf { it >= 0 }
    }

    private fun applyHandleDelta(handle: Handle, deltaX: Float) {
        val index = selectedIndex ?: return
        val current = cuts.getOrNull(index) ?: return
        val deltaTime = deltaX.toDouble() / max(pixelsPerSecond, 0.001f).toDouble()
        val updated = when (handle) {
            Handle.START -> {
                val newStart = min(
                    max(0.0, current.startTime + deltaTime),
                    current.endTime - VideoCut.MINIMUM_EDITING_DURATION_SEC,
                )
                current.copy(startTime = newStart)
            }
            Handle.END -> {
                val newEnd = max(
                    min(duration, current.endTime + deltaTime),
                    current.startTime + VideoCut.MINIMUM_EDITING_DURATION_SEC,
                )
                current.copy(endTime = newEnd)
            }
        }

        val mutable = cuts.toMutableList()
        mutable[index] = updated
        cuts = mutable
        onUpdateSelectedCut?.invoke(updated, handle)
    }

    private fun finishHandleDrag(handle: Handle) {
        activeHandle = null
        parent?.requestDisallowInterceptTouchEvent(false)
        onHandleDragStateChanged?.invoke(handle, false)
    }

    private fun computeCutRect(cut: VideoCut, viewHeight: Float, outRect: RectF) {
        val startX = (cut.startTime * pixelsPerSecond).toFloat()
        val endX = (cut.endTime * pixelsPerSecond).toFloat()
        val verticalInset = 2f * density
        outRect.set(
            startX,
            verticalInset,
            max(startX + 2f * density, endX),
            max(verticalInset + 1f, viewHeight - verticalInset),
        )
    }
}
