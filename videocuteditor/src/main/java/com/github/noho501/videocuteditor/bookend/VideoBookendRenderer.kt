package com.github.noho501.videocuteditor.bookend

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.github.noho501.videocuteditor.model.VideoBookendAlignment
import com.github.noho501.videocuteditor.model.VideoBookendBackground
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoBookendFont
import com.github.noho501.videocuteditor.model.VideoBookendGradient
import com.github.noho501.videocuteditor.model.VideoBookendLayout
import com.github.noho501.videocuteditor.model.VideoBookendTemplate
import com.github.noho501.videocuteditor.model.VideoBookendText
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Deterministic Intro/Outro rendering engine shared by real-time preview, thumbnail generation,
 * and offline MP4 export — matching iOS `VideoBookendRenderer.swift` 1:1.
 *
 * Immutable static layers (background, decoration, logo/title/subtitle elements, championship glow)
 * are rasterized once on construction. Per-frame evaluation only composites cached bitmaps.
 */
class VideoBookendRenderer(
    configuration: VideoBookendConfiguration,
    width: Int,
    height: Int,
) {
    val configuration: VideoBookendConfiguration = configuration.validated()
    val width: Int = width.coerceAtLeast(2)
    val height: Int = height.coerceAtLeast(2)

    private val backgroundBitmap: Bitmap
    private val decorationBitmap: Bitmap
    private val elementBitmaps: List<Bitmap>
    private val lightBitmap: Bitmap?

    @Volatile
    private var released = false

    init {
        backgroundBitmap = buildBackground(this.configuration, this.width, this.height)
        decorationBitmap = raster(this.width, this.height) { canvas ->
            drawDecoration(this.configuration, this.width.toFloat(), this.height.toFloat(), canvas)
        }
        elementBitmaps = buildElements(this.configuration, this.width, this.height)
        lightBitmap = if (this.configuration.template == VideoBookendTemplate.CHAMPIONSHIP) {
            raster(this.width, this.height) { canvas ->
                val w = this.width.toFloat()
                val h = this.height.toFloat()
                val midX = w * 0.5f
                val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        midX - w * 0.1f,
                        0f,
                        midX + w * 0.1f,
                        h,
                        intArrayOf(
                            Color.TRANSPARENT,
                            Color.argb((0.13f * 255f).roundToInt(), 255, 255, 255),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRect(0f, 0f, w, h, glowPaint)
            }
        } else {
            null
        }
    }

    /**
     * Composites a deterministic frame at [timestampSec] directly onto [targetCanvas].
     */
    fun renderFrame(timestampSec: Double, targetCanvas: Canvas) {
        if (released) return
        val c = configuration
        val t = if (timestampSec.isFinite()) timestampSec.coerceIn(0.0, c.duration) else 0.0
        val w = width.toFloat()
        val h = height.toFloat()

        targetCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        targetCanvas.drawBitmap(backgroundBitmap, 0f, 0f, paint)

        val driftX = BookendAnimationMath.decorationDriftX(c.template, t, w)
        drawAnimatedBitmap(
            canvas = targetCanvas,
            bitmap = decorationBitmap,
            timeSec = t,
            index = 0,
            extraTranslationX = driftX,
            paint = paint,
        )

        elementBitmaps.forEachIndexed { idx, layer ->
            drawAnimatedBitmap(
                canvas = targetCanvas,
                bitmap = layer,
                timeSec = t,
                index = idx + 1,
                extraTranslationX = 0f,
                paint = paint,
            )
        }

        lightBitmap?.let { glow ->
            val sweepX = BookendAnimationMath.championshipLightOffsetX(t, c.duration, w)
            paint.alpha = 255
            targetCanvas.save()
            targetCanvas.translate(sweepX, 0f)
            targetCanvas.drawBitmap(glow, 0f, 0f, paint)
            targetCanvas.restore()
        }
    }

    /**
     * Renders a frame at [timestampSec] into [reuseBitmap] (if matching dimensions) or a new Bitmap.
     */
    fun renderBitmap(timestampSec: Double, reuseBitmap: Bitmap? = null): Bitmap {
        val target = if (reuseBitmap != null && !reuseBitmap.isRecycled &&
            reuseBitmap.width == width && reuseBitmap.height == height
        ) {
            reuseBitmap
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        val canvas = Canvas(target)
        renderFrame(timestampSec, canvas)
        return target
    }

    /**
     * Convenience helper for rendering a static thumbnail frame.
     */
    fun thumbnail(timestampSec: Double = 1.0): Bitmap = renderBitmap(timestampSec)

    fun release() {
        if (released) return
        released = true
        if (!backgroundBitmap.isRecycled) backgroundBitmap.recycle()
        if (!decorationBitmap.isRecycled) decorationBitmap.recycle()
        elementBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        lightBitmap?.let { if (!it.isRecycled) it.recycle() }
    }

    private fun drawAnimatedBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        timeSec: Double,
        index: Int,
        extraTranslationX: Float,
        paint: Paint,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val transform = BookendAnimationMath.evaluateLayerTransform(
            configuration = configuration,
            timeSec = timeSec,
            index = index,
            width = w,
            height = h,
        )
        if (transform.alpha <= 0.001f) return

        canvas.save()
        if (transform.translationX != 0f || transform.translationY != 0f) {
            canvas.translate(transform.translationX, transform.translationY)
        }
        if (transform.scale != 1f) {
            canvas.scale(transform.scale, transform.scale, w * 0.5f, h * 0.5f)
        }
        if (transform.hasClip) {
            canvas.clipRect(
                transform.clipLeft,
                transform.clipTop,
                transform.clipRight,
                transform.clipBottom,
            )
        }
        if (extraTranslationX != 0f) {
            canvas.translate(extraTranslationX, 0f)
        }
        paint.alpha = (transform.alpha * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        canvas.restore()
    }

    companion object {
        private fun raster(width: Int, height: Int, draw: (Canvas) -> Unit): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            draw(canvas)
            return bitmap
        }

        private fun buildBackground(
            c: VideoBookendConfiguration,
            width: Int,
            height: Int,
        ): Bitmap {
            val w = width.toFloat()
            val h = height.toFloat()
            val u = min(w, h)
            val palette = BookendAnimationMath.palette(c.template)

            var bitmap = raster(width, height) { canvas ->
                val baseColor = if (c.background == VideoBookendBackground.TEMPLATE_DEFAULT) {
                    palette.backgroundBase.toColorInt()
                } else {
                    c.backgroundColor.toColorInt()
                }
                canvas.drawColor(baseColor)

                if (c.background == VideoBookendBackground.GRADIENT ||
                    c.background == VideoBookendBackground.TEMPLATE_DEFAULT
                ) {
                    val endColor = if (c.background == VideoBookendBackground.TEMPLATE_DEFAULT) {
                        palette.primary.withAlpha(0.16).toColorInt()
                    } else {
                        c.gradientColor.toColorInt()
                    }
                    val endX = if (c.gradientDirection == VideoBookendGradient.VERTICAL) 0f else w
                    val endY = if (c.gradientDirection == VideoBookendGradient.HORIZONTAL) 0f else h
                    val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            0f,
                            0f,
                            endX,
                            endY,
                            baseColor,
                            endColor,
                            Shader.TileMode.CLAMP,
                        )
                    }
                    canvas.drawRect(0f, 0f, w, h, gradientPaint)
                }

                if (c.background == VideoBookendBackground.IMAGE && c.backgroundImageData != null) {
                    val image = decodeSampledBitmap(c.backgroundImageData, width, height)
                    if (image != null && image.width > 0 && image.height > 0) {
                        val sx = w / image.width.toFloat()
                        val sy = h / image.height.toFloat()
                        val scale = (if (c.imageAspectFill) max(sx, sy) else min(sx, sy)) *
                            c.imageScale.toFloat()
                        val drawW = image.width * scale
                        val drawH = image.height * scale
                        val left = (w - drawW) * 0.5f + c.imagePositionX.toFloat() * w * 0.5f
                        val top = (h - drawH) * 0.5f + c.imagePositionY.toFloat() * h * 0.5f
                        val dst = RectF(left, top, left + drawW, top + drawH)
                        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        canvas.drawBitmap(image, null, dst, imgPaint)
                        image.recycle()
                    }
                }
            }

            if (c.background == VideoBookendBackground.IMAGE) {
                if (c.blur > 0.0) {
                    val radiusPx = (c.blur * u / 1080.0).toFloat()
                    val blurred = BitmapBlurHelper.blur(bitmap, radiusPx)
                    if (blurred !== bitmap) {
                        bitmap.recycle()
                        bitmap = blurred
                    }
                }
                if (c.darkOverlay > 0.0) {
                    val overlayAlpha = (c.darkOverlay * 255.0).roundToInt().coerceIn(0, 255)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.argb(overlayAlpha, 0, 0, 0))
                }
            }
            return bitmap
        }

        private fun drawDecoration(
            c: VideoBookendConfiguration,
            w: Float,
            h: Float,
            canvas: Canvas,
        ) {
            val palette = BookendAnimationMath.palette(c.template)
            val primary = (c.primaryColor ?: palette.primary).toColorInt()
            val secondary = (c.secondaryColor ?: palette.secondary).toColorInt()
            val u = min(w, h)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            when (c.template) {
                VideoBookendTemplate.SPORTS_DYNAMIC -> {
                    paint.style = Paint.Style.FILL
                    paint.color = primary
                    val path = Path()
                    for (i in 0 until 3) {
                        val x = i * u * 0.07f
                        path.reset()
                        path.moveTo(x - u * 0.3f, h)
                        path.lineTo(x + u * 0.3f, 0f)
                        path.lineTo(x + u * 0.34f, 0f)
                        path.lineTo(x - u * 0.26f, h)
                        path.close()
                        canvas.drawPath(path, paint)
                    }
                    paint.color = secondary
                    canvas.drawRect(
                        w * 0.65f,
                        h * 0.88f,
                        w * 0.95f,
                        h * 0.88f + u * 0.012f,
                        paint,
                    )
                }

                VideoBookendTemplate.MINIMAL -> {
                    paint.style = Paint.Style.FILL
                    paint.color = primary
                    canvas.drawRect(
                        w * 0.45f,
                        h * 0.18f,
                        w * 0.55f,
                        h * 0.18f + max(1f, u * 0.003f),
                        paint,
                    )
                    paint.color = secondary
                    canvas.drawRect(
                        w * 0.49f,
                        h * 0.82f,
                        w * 0.51f,
                        h * 0.82f + max(1f, u * 0.003f),
                        paint,
                    )
                }

                VideoBookendTemplate.BROADCAST -> {
                    paint.style = Paint.Style.FILL
                    paint.color = primary
                    canvas.drawRect(0f, h * 0.79f, w * 0.72f, h * 0.85f, paint)
                    paint.color = secondary
                    canvas.drawRect(w * 0.72f, h * 0.79f, w, h * 0.85f, paint)

                    paint.style = Paint.Style.STROKE
                    paint.color = Color.argb(26, 255, 255, 255)
                    paint.strokeWidth = 1f
                    for (i in 0 until 12) {
                        val x = w * i / 12f
                        canvas.drawLine(x, 0f, x, h, paint)
                    }
                }

                VideoBookendTemplate.CHAMPIONSHIP -> {
                    paint.style = Paint.Style.STROKE
                    paint.color = primary
                    paint.strokeWidth = max(1f, u * 0.002f)
                    val inset1 = u * 0.045f
                    val inset2 = u * 0.06f
                    canvas.drawRect(inset1, inset1, w - inset1, h - inset1, paint)
                    canvas.drawRect(inset2, inset2, w - inset2, h - inset2, paint)

                    paint.style = Paint.Style.FILL
                    val dotSize = max(1.5f, u * 0.004f)
                    for (i in 0 until 30) {
                        val x = ((i * 137) % 997) / 997f * w
                        val y = ((i * 239) % 991) / 991f * h
                        val alpha = (((i % 4) + 1) * 0.12f * 255f).roundToInt().coerceIn(0, 255)
                        paint.color = (primary and 0x00FFFFFF) or (alpha shl 24)
                        canvas.drawOval(x, y, x + dotSize, y + dotSize, paint)
                    }
                }

                VideoBookendTemplate.ENERGY -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = max(1.5f, u * 0.018f)
                    for (i in 0 until 7) {
                        val base = if (i % 2 == 0) primary else secondary
                        paint.color = (base and 0x00FFFFFF) or (204 shl 24) // 0.8 alpha
                        val y = i * h * 0.18f
                        canvas.drawLine(0f, y, w * 0.2f, y - h * 0.2f, paint)
                        canvas.drawLine(w * 0.8f, y + h * 0.2f, w, y, paint)
                    }
                }

                VideoBookendTemplate.RETRO -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = max(1.5f, u * 0.018f)
                    for (i in 0 until 5) {
                        val base = if (i % 2 == 0) primary else secondary
                        paint.color = (base and 0x00FFFFFF) or (179 shl 24) // 0.7 alpha
                        val left = w * 0.5f - u * 0.48f + i * u * 0.025f
                        val top = h * 0.5f - u * 0.48f + i * u * 0.025f
                        val diameter = u * (0.96f - i * 0.05f)
                        canvas.drawOval(left, top, left + diameter, top + diameter, paint)
                    }
                    paint.style = Paint.Style.FILL
                    paint.color = (primary and 0x00FFFFFF) or (31 shl 24) // 0.12 alpha
                    val step = max(2, (u / 180f).toInt())
                    var y = 0
                    while (y < h.toInt()) {
                        canvas.drawRect(0f, y.toFloat(), w, y + 1f, paint)
                        y += step
                    }
                }
            }
        }

        private fun buildElements(
            c: VideoBookendConfiguration,
            width: Int,
            height: Int,
        ): List<Bitmap> {
            val w = width.toFloat()
            val h = height.toFloat()
            val u = min(w, h)
            val layout = BookendAnimationMath.resolveLayout(c.template, c.layout)

            val logoSide = u * c.logoSize.toFloat()
            val decodedLogo = c.logoData?.let {
                decodeSampledBitmap(it, max(2, logoSide.roundToInt()), max(2, logoSide.roundToInt()))
            }
            val hasLogo = decodedLogo != null && layout != VideoBookendLayout.TEXT_ONLY
            val hasText = layout != VideoBookendLayout.LOGO_ONLY

            val gap = u * 0.04f
            val safe = RectF(u * 0.12f, u * 0.12f, w - u * 0.12f, h - u * 0.12f)
            var textRect = RectF(safe.left, h * 0.35f, safe.right, h * 0.65f)
            var logoRect = RectF(
                w * 0.5f - logoSide * 0.5f,
                h * 0.5f - logoSide * 0.5f,
                w * 0.5f + logoSide * 0.5f,
                h * 0.5f + logoSide * 0.5f,
            )

            if (hasLogo && hasText) {
                if (layout == VideoBookendLayout.LEFT || layout == VideoBookendLayout.RIGHT) {
                    val logoLeft = if (layout == VideoBookendLayout.LEFT) safe.left else safe.right - logoSide
                    logoRect = RectF(logoLeft, logoRect.top, logoLeft + logoSide, logoRect.bottom)
                    val textLeft = if (layout == VideoBookendLayout.LEFT) logoRect.right + gap else safe.left
                    val textWidth = max(u * 0.2f, safe.width() - logoSide - gap)
                    textRect = RectF(textLeft, h * 0.30f, textLeft + textWidth, h * 0.70f)
                } else {
                    val totalHeight = logoSide + gap + textRect.height()
                    val top = (h - totalHeight) * 0.5f
                    if (layout == VideoBookendLayout.BELOW) {
                        textRect = RectF(textRect.left, top, textRect.right, top + textRect.height())
                        logoRect = RectF(logoRect.left, textRect.bottom + gap, logoRect.right, textRect.bottom + gap + logoSide)
                    } else {
                        logoRect = RectF(logoRect.left, top, logoRect.right, top + logoSide)
                        textRect = RectF(textRect.left, logoRect.bottom + gap, textRect.right, logoRect.bottom + gap + textRect.height())
                    }
                }
            }

            val layers = mutableListOf<Bitmap>()
            if (decodedLogo != null && layout != VideoBookendLayout.TEXT_ONLY && decodedLogo.width > 0 && decodedLogo.height > 0) {
                layers += raster(width, height) { canvas ->
                    val scale = min(
                        logoRect.width() / decodedLogo.width.toFloat(),
                        logoRect.height() / decodedLogo.height.toFloat(),
                    )
                    val drawW = decodedLogo.width * scale
                    val drawH = decodedLogo.height * scale
                    val dst = RectF(
                        logoRect.centerX() - drawW * 0.5f,
                        logoRect.centerY() - drawH * 0.5f,
                        logoRect.centerX() + drawW * 0.5f,
                        logoRect.centerY() + drawH * 0.5f,
                    )
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    canvas.drawBitmap(decodedLogo, null, dst, paint)
                }
            }
            decodedLogo?.recycle()

            if (hasText) {
                val titleVisible = c.title.isVisible && c.title.text.isNotEmpty()
                val subtitleVisible = c.subtitle.isVisible && c.subtitle.text.isNotEmpty()
                val titleRect = if (subtitleVisible) {
                    RectF(textRect.left, textRect.top, textRect.right, textRect.top + textRect.height() * 0.67f)
                } else {
                    textRect
                }
                val subtitleRect = if (titleVisible) {
                    RectF(textRect.left, textRect.top + textRect.height() * 0.70f, textRect.right, textRect.bottom)
                } else {
                    textRect
                }
                if (titleVisible) {
                    layers += raster(width, height) { canvas ->
                        drawTextLayer(c.title, c.template, titleRect, u, canvas)
                    }
                }
                if (subtitleVisible) {
                    layers += raster(width, height) { canvas ->
                        drawTextLayer(c.subtitle, c.template, subtitleRect, u, canvas)
                    }
                }
            }
            return layers
        }

        private fun drawTextLayer(
            text: VideoBookendText,
            template: VideoBookendTemplate,
            rect: RectF,
            unit: Float,
            canvas: Canvas,
        ) {
            val availableWidth = max(1, rect.width().roundToInt())
            val availableHeight = max(1f, rect.height())
            val resolvedFont = BookendAnimationMath.resolveFont(template, text.font)
            val baseFamily = when (resolvedFont) {
                VideoBookendFont.SERIF -> Typeface.SERIF
                VideoBookendFont.MONOSPACED -> Typeface.MONOSPACE
                VideoBookendFont.ROUNDED,
                VideoBookendFont.SYSTEM,
                VideoBookendFont.TEMPLATE_DEFAULT,
                -> Typeface.SANS_SERIF
            }
            val weight = BookendAnimationMath.toAndroidFontWeight(text.weight)
            val typeface = Typeface.create(baseFamily, weight, false)
            val alignment = when (text.alignment) {
                VideoBookendAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
                VideoBookendAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
                VideoBookendAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            }

            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                this.typeface = typeface
                color = text.color.toColorInt()
                if (text.shadow) {
                    setShadowLayer(
                        max(1f, unit * 0.007f),
                        0f,
                        unit * 0.003f,
                        Color.argb(179, 0, 0, 0),
                    )
                }
            }

            var textSizePx = (text.fontSize * unit / 1080.0).toFloat().coerceAtLeast(6f)
            var layout: StaticLayout
            while (true) {
                paint.textSize = textSizePx
                layout = StaticLayout.Builder
                    .obtain(text.text, 0, text.text.length, paint, availableWidth)
                    .setAlignment(alignment)
                    .setIncludePad(false)
                    .build()
                if (layout.height <= availableHeight || textSizePx <= 6f) {
                    break
                }
                textSizePx = max(6f, textSizePx * 0.9f)
            }

            val drawHeight = min(availableHeight, layout.height.toFloat())
            val startY = rect.centerY() - drawHeight * 0.5f
            canvas.save()
            canvas.clipRect(rect)
            canvas.translate(rect.left, startY)
            layout.draw(canvas)
            canvas.restore()
        }

        internal fun decodeSampledBitmap(data: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            val targetW = max(2, reqWidth)
            val targetH = max(2, reqHeight)
            while ((bounds.outWidth / (sampleSize * 2)) >= targetW &&
                (bounds.outHeight / (sampleSize * 2)) >= targetH
            ) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return runCatching { BitmapFactory.decodeByteArray(data, 0, data.size, options) }.getOrNull()
        }
    }
}
