package com.github.noho501.videocuteditor.bookend

import com.github.noho501.videocuteditor.model.VideoBookendColor
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoBookendEffect
import com.github.noho501.videocuteditor.model.VideoBookendFont
import com.github.noho501.videocuteditor.model.VideoBookendLayout
import com.github.noho501.videocuteditor.model.VideoBookendTemplate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Default color triple `(primary, secondary, backgroundBase)` for a [VideoBookendTemplate].
 */
data class BookendTemplatePalette(
    val primary: VideoBookendColor,
    val secondary: VideoBookendColor,
    val backgroundBase: VideoBookendColor,
)

/**
 * Evaluated per-layer transform, clip, and opacity in Android Canvas Y-down pixel coordinates.
 */
data class BookendLayerTransform(
    val alpha: Float = 1f,
    val scale: Float = 1f,
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val clipLeft: Float = 0f,
    val clipTop: Float = 0f,
    val clipRight: Float = 1f,
    val clipBottom: Float = 1f,
    val hasClip: Boolean = false,
)

/**
 * Pure-Kotlin math helper matching iOS `VideoBookendRenderer.swift` 1:1.
 * Kept free of Android graphics types so every formula is directly unit-testable on the JVM.
 */
object BookendAnimationMath {

    fun palette(template: VideoBookendTemplate): BookendTemplatePalette = when (template) {
        VideoBookendTemplate.SPORTS_DYNAMIC -> BookendTemplatePalette(
            primary = VideoBookendColor.fromColorInt(0xFFFFD60A.toInt()),
            secondary = VideoBookendColor.fromColorInt(0xFF32ADE6.toInt()),
            backgroundBase = VideoBookendColor(0.025, 0.055, 0.1),
        )
        VideoBookendTemplate.MINIMAL -> BookendTemplatePalette(
            primary = VideoBookendColor.WHITE,
            secondary = VideoBookendColor(0.667, 0.667, 0.667),
            backgroundBase = VideoBookendColor(0.08, 0.08, 0.08),
        )
        VideoBookendTemplate.BROADCAST -> BookendTemplatePalette(
            primary = VideoBookendColor.fromColorInt(0xFFFF3B30.toInt()),
            secondary = VideoBookendColor.fromColorInt(0xFF007AFF.toInt()),
            backgroundBase = VideoBookendColor(0.02, 0.06, 0.15),
        )
        VideoBookendTemplate.CHAMPIONSHIP -> BookendTemplatePalette(
            primary = VideoBookendColor(0.87, 0.68, 0.3),
            secondary = VideoBookendColor.WHITE,
            backgroundBase = VideoBookendColor(0.025, 0.025, 0.025),
        )
        VideoBookendTemplate.ENERGY -> BookendTemplatePalette(
            primary = VideoBookendColor.fromColorInt(0xFFFF2D55.toInt()),
            secondary = VideoBookendColor.fromColorInt(0xFF32ADE6.toInt()),
            backgroundBase = VideoBookendColor(0.1, 0.015, 0.2),
        )
        VideoBookendTemplate.RETRO -> BookendTemplatePalette(
            primary = VideoBookendColor(0.94, 0.45, 0.23),
            secondary = VideoBookendColor(0.25, 0.62, 0.6),
            backgroundBase = VideoBookendColor(0.22, 0.13, 0.12),
        )
    }

    fun resolveLayout(template: VideoBookendTemplate, layout: VideoBookendLayout): VideoBookendLayout {
        if (layout != VideoBookendLayout.TEMPLATE_DEFAULT) return layout
        return when (template) {
            VideoBookendTemplate.BROADCAST -> VideoBookendLayout.LEFT
            VideoBookendTemplate.RETRO -> VideoBookendLayout.BELOW
            else -> VideoBookendLayout.ABOVE
        }
    }

    fun resolveEffect(template: VideoBookendTemplate, effect: VideoBookendEffect): VideoBookendEffect {
        if (effect != VideoBookendEffect.TEMPLATE_DEFAULT) return effect
        return when (template) {
            VideoBookendTemplate.SPORTS_DYNAMIC -> VideoBookendEffect.SLIDE_LEFT
            VideoBookendTemplate.MINIMAL, VideoBookendTemplate.CHAMPIONSHIP -> VideoBookendEffect.FADE
            VideoBookendTemplate.BROADCAST -> VideoBookendEffect.WIPE
            VideoBookendTemplate.ENERGY -> VideoBookendEffect.GLITCH
            VideoBookendTemplate.RETRO -> VideoBookendEffect.ZOOM
        }
    }

    fun resolveFont(template: VideoBookendTemplate, font: VideoBookendFont): VideoBookendFont {
        if (font != VideoBookendFont.TEMPLATE_DEFAULT) return font
        return when (template) {
            VideoBookendTemplate.RETRO, VideoBookendTemplate.CHAMPIONSHIP -> VideoBookendFont.SERIF
            VideoBookendTemplate.BROADCAST -> VideoBookendFont.MONOSPACED
            else -> VideoBookendFont.SYSTEM
        }
    }

    /**
     * Maps iOS UIFont.Weight raw value `[-1.0 .. 1.0]` to Android API 28+ font weight `[100 .. 900]`.
     */
    fun toAndroidFontWeight(iosWeight: Double): Int {
        val w = if (iosWeight.isFinite()) iosWeight.coerceIn(-1.0, 1.0) else 0.6
        val mapped = if (w <= 0.0) {
            (400.0 + w * 300.0).roundToInt()
        } else {
            (400.0 + w * 500.0).roundToInt()
        }
        return mapped.coerceIn(100, 900)
    }

    /**
     * Computes continuous horizontal ambient drift for the template decoration layer.
     */
    fun decorationDriftX(template: VideoBookendTemplate, timeSec: Double, width: Float): Float {
        if (template == VideoBookendTemplate.MINIMAL) return 0f
        val frequency = when (template) {
            VideoBookendTemplate.ENERGY -> 8.0
            VideoBookendTemplate.SPORTS_DYNAMIC -> 3.0
            else -> 1.5
        }
        val amplitude = if (
            template == VideoBookendTemplate.ENERGY || template == VideoBookendTemplate.SPORTS_DYNAMIC
        ) {
            0.035
        } else {
            0.012
        }
        return (sin(timeSec * frequency) * amplitude * width).toFloat()
    }

    /**
     * Computes horizontal light-sweep offset for the Championship template glow pass.
     */
    fun championshipLightOffsetX(timeSec: Double, durationSec: Double, width: Float): Float {
        val safeDuration = durationSec.coerceAtLeast(0.001)
        return (width * (timeSec / safeDuration * 2.0 - 1.0)).toFloat()
    }

    /**
     * Evaluates entrance/exit layer transform at [timeSec] for layer [index]
     * (0 = decoration, 1..N = logo/title/subtitle).
     *
     * Note on Y-axis orientation: CoreImage on iOS uses Y-up while Android Canvas uses Y-down,
     * so [VideoBookendEffect.SLIDE_UP] starts below (`+Y`) and slides to `0`, and
     * [VideoBookendEffect.SLIDE_DOWN] starts above (`-Y`) and slides to `0`.
     */
    fun evaluateLayerTransform(
        configuration: VideoBookendConfiguration,
        timeSec: Double,
        index: Int,
        width: Float,
        height: Float,
    ): BookendLayerTransform {
        val duration = configuration.duration.coerceAtLeast(0.1)
        val t = if (timeSec.isFinite()) timeSec.coerceIn(0.0, duration) else 0.0
        val d = min(configuration.animationDuration, duration * 0.35).coerceAtLeast(0.001)
        val delay = index * min(0.07, duration * 0.025)
        val entering = t < duration / 2.0
        val raw = if (entering) {
            (t - delay) / d
        } else {
            (duration - t - delay * 0.4) / d
        }
        val p = raw.coerceIn(0.0, 1.0)
        val eased = p * p * (3.0 - 2.0 * p)

        val effect = resolveEffect(
            template = configuration.template,
            effect = if (entering) configuration.entrance else configuration.exit,
        )
        if (effect == VideoBookendEffect.NONE) {
            return BookendLayerTransform(
                alpha = 1f,
                clipRight = width,
                clipBottom = height,
            )
        }

        var scale = 1f
        var tx = 0f
        var ty = 0f
        var clipLeft = 0f
        var clipTop = 0f
        var clipRight = width
        var clipBottom = height
        var hasClip = false

        when (effect) {
            VideoBookendEffect.ZOOM -> {
                scale = (0.8 + eased * 0.2).toFloat()
            }
            VideoBookendEffect.BOUNCE -> {
                scale = (1.0 - (1.0 - eased) * cos(p * PI * 3.0) * 0.35).toFloat()
            }
            VideoBookendEffect.SLIDE_UP -> {
                // Y-down Canvas: enter from below (+Y) moving upward toward 0.
                ty = ((1.0 - eased) * height * 0.2).toFloat()
            }
            VideoBookendEffect.SLIDE_DOWN -> {
                // Y-down Canvas: enter from above (-Y) moving downward toward 0.
                ty = (-(1.0 - eased) * height * 0.2).toFloat()
            }
            VideoBookendEffect.SLIDE_LEFT -> {
                tx = ((1.0 - eased) * width * 0.3).toFloat()
            }
            VideoBookendEffect.SLIDE_RIGHT -> {
                tx = (-(1.0 - eased) * width * 0.3).toFloat()
            }
            VideoBookendEffect.REVEAL -> {
                hasClip = true
                clipTop = (height * (1.0 - eased) / 2.0).toFloat()
                clipBottom = clipTop + (height * eased).toFloat()
            }
            VideoBookendEffect.WIPE -> {
                hasClip = true
                clipRight = (width * eased).toFloat()
            }
            VideoBookendEffect.GLITCH -> {
                tx = (sin(t * 100.0) * (1.0 - eased) * width * 0.04).toFloat()
            }
            VideoBookendEffect.FADE,
            VideoBookendEffect.NONE,
            VideoBookendEffect.TEMPLATE_DEFAULT,
            -> Unit
        }

        return BookendLayerTransform(
            alpha = eased.toFloat().coerceIn(0f, 1f),
            scale = scale,
            translationX = tx,
            translationY = ty,
            clipLeft = clipLeft,
            clipTop = clipTop,
            clipRight = clipRight,
            clipBottom = clipBottom,
            hasClip = hasClip,
        )
    }
}
