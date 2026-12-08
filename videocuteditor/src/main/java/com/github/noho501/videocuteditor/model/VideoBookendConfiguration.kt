package com.github.noho501.videocuteditor.model

import androidx.annotation.ColorInt
import kotlin.math.roundToInt

/**
 * Built-in Intro/Outro visual templates matching iOS VideoCutEditor 1:1.
 */
enum class VideoBookendTemplate(val rawValue: String) {
    SPORTS_DYNAMIC("Sports Dynamic"),
    MINIMAL("Minimal"),
    BROADCAST("Broadcast"),
    CHAMPIONSHIP("Championship"),
    ENERGY("Energy"),
    RETRO("Retro");

    companion object {
        fun fromRawValue(value: String?): VideoBookendTemplate =
            entries.firstOrNull { it.rawValue == value } ?: SPORTS_DYNAMIC
    }
}

/**
 * Logo and text composition layouts for Intro/Outro clips.
 */
enum class VideoBookendLayout(val rawValue: String) {
    TEMPLATE_DEFAULT("Template Default"),
    ABOVE("Logo above text"),
    BELOW("Logo below text"),
    LEFT("Logo on the left"),
    RIGHT("Logo on the right"),
    LOGO_ONLY("Logo only"),
    TEXT_ONLY("Text only");

    companion object {
        fun fromRawValue(value: String?): VideoBookendLayout =
            entries.firstOrNull { it.rawValue == value } ?: TEMPLATE_DEFAULT
    }
}

/**
 * Entrance and exit animation effects for Intro/Outro layers.
 */
enum class VideoBookendEffect(val rawValue: String) {
    TEMPLATE_DEFAULT("Template Default"),
    NONE("None"),
    FADE("Fade"),
    ZOOM("Zoom"),
    SLIDE_UP("Slide Up"),
    SLIDE_DOWN("Slide Down"),
    SLIDE_LEFT("Slide Left"),
    SLIDE_RIGHT("Slide Right"),
    REVEAL("Reveal"),
    WIPE("Wipe"),
    GLITCH("Glitch"),
    BOUNCE("Bounce");

    companion object {
        fun fromRawValue(value: String?): VideoBookendEffect =
            entries.firstOrNull { it.rawValue == value } ?: TEMPLATE_DEFAULT
    }
}

/**
 * Background fill styles for Intro/Outro clips.
 */
enum class VideoBookendBackground(val rawValue: String) {
    TEMPLATE_DEFAULT("Template Default"),
    SOLID("Solid Color"),
    GRADIENT("Gradient Color"),
    IMAGE("Custom Image");

    companion object {
        fun fromRawValue(value: String?): VideoBookendBackground =
            entries.firstOrNull { it.rawValue == value } ?: TEMPLATE_DEFAULT
    }
}

/**
 * Gradient sweep directions for [VideoBookendBackground.GRADIENT] and template defaults.
 */
enum class VideoBookendGradient(val rawValue: String) {
    VERTICAL("Vertical"),
    HORIZONTAL("Horizontal"),
    DIAGONAL("Diagonal");

    companion object {
        fun fromRawValue(value: String?): VideoBookendGradient =
            entries.firstOrNull { it.rawValue == value } ?: DIAGONAL
    }
}

/**
 * Horizontal text alignment for Intro/Outro title and subtitle layers.
 */
enum class VideoBookendAlignment(val rawValue: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right");

    companion object {
        fun fromRawValue(value: String?): VideoBookendAlignment =
            entries.firstOrNull { it.rawValue == value } ?: CENTER
    }
}

/**
 * System font family categories for Intro/Outro text layers.
 */
enum class VideoBookendFont(val rawValue: String) {
    TEMPLATE_DEFAULT("Template Default"),
    SYSTEM("System"),
    ROUNDED("Rounded"),
    SERIF("Serif"),
    MONOSPACED("Monospaced");

    companion object {
        fun fromRawValue(value: String?): VideoBookendFont =
            entries.firstOrNull { it.rawValue == value } ?: TEMPLATE_DEFAULT
    }
}

/**
 * Normalized RGBA color in [0.0, 1.0] matching iOS VideoBookendColor.
 */
data class VideoBookendColor(
    val red: Double,
    val green: Double,
    val blue: Double,
    val alpha: Double = 1.0,
) {
    @ColorInt
    fun toColorInt(): Int {
        val a = (safeChannel(alpha) * 255.0).roundToInt().coerceIn(0, 255)
        val r = (safeChannel(red) * 255.0).roundToInt().coerceIn(0, 255)
        val g = (safeChannel(green) * 255.0).roundToInt().coerceIn(0, 255)
        val b = (safeChannel(blue) * 255.0).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun withAlpha(newAlpha: Double): VideoBookendColor = copy(alpha = safeChannel(newAlpha))

    companion object {
        val WHITE = VideoBookendColor(1.0, 1.0, 1.0, 1.0)
        val BLACK = VideoBookendColor(0.0, 0.0, 0.0, 1.0)

        fun fromColorInt(@ColorInt color: Int): VideoBookendColor = VideoBookendColor(
            red = ((color ushr 16) and 0xFF) / 255.0,
            green = ((color ushr 8) and 0xFF) / 255.0,
            blue = (color and 0xFF) / 255.0,
            alpha = ((color ushr 24) and 0xFF) / 255.0,
        )

        private fun safeChannel(value: Double): Double =
            if (value.isFinite()) value.coerceIn(0.0, 1.0) else 0.0
    }
}

/**
 * Styling and content for a title or subtitle layer.
 *
 * @property fontSize Point size in a reference canvas whose short edge is 1080px.
 * @property weight Font weight on [-1.0 (ultralight) .. 1.0 (black)] matching iOS UIFont.Weight.
 */
data class VideoBookendText(
    val text: String = "",
    val isVisible: Boolean = true,
    val font: VideoBookendFont = VideoBookendFont.TEMPLATE_DEFAULT,
    val fontSize: Double = 96.0,
    val weight: Double = 0.6,
    val color: VideoBookendColor = VideoBookendColor.WHITE,
    val alignment: VideoBookendAlignment = VideoBookendAlignment.CENTER,
    val shadow: Boolean = false,
)

/**
 * Immutable value configuration for an Intro or Outro clip.
 * Image and audio bytes are owned directly by the configuration so imported SAF/Picker assets
 * remain valid after temporary URI permissions expire.
 */
data class VideoBookendConfiguration(
    val template: VideoBookendTemplate = VideoBookendTemplate.SPORTS_DYNAMIC,
    val duration: Double = 3.0,
    val title: VideoBookendText = VideoBookendText(text = "", fontSize = 96.0),
    val subtitle: VideoBookendText = VideoBookendText(text = "", fontSize = 42.0),
    val logoData: ByteArray? = null,
    val logoSize: Double = 0.24,
    val layout: VideoBookendLayout = VideoBookendLayout.TEMPLATE_DEFAULT,
    val background: VideoBookendBackground = VideoBookendBackground.TEMPLATE_DEFAULT,
    val backgroundColor: VideoBookendColor = VideoBookendColor.BLACK,
    val gradientColor: VideoBookendColor = VideoBookendColor(red = 0.1, green = 0.2, blue = 0.35),
    val gradientDirection: VideoBookendGradient = VideoBookendGradient.DIAGONAL,
    val backgroundImageData: ByteArray? = null,
    val imageAspectFill: Boolean = true,
    val imageScale: Double = 1.0,
    val imagePositionX: Double = 0.0,
    val imagePositionY: Double = 0.0,
    val blur: Double = 0.0,
    val darkOverlay: Double = 0.25,
    val primaryColor: VideoBookendColor? = null,
    val secondaryColor: VideoBookendColor? = null,
    val entrance: VideoBookendEffect = VideoBookendEffect.TEMPLATE_DEFAULT,
    val exit: VideoBookendEffect = VideoBookendEffect.TEMPLATE_DEFAULT,
    val animationDuration: Double = 0.6,
    val audioData: ByteArray? = null,
    val audioFileExtension: String = "m4a",
    val audioVolume: Double = 1.0,
    val audioFadeIn: Double = 0.2,
    val audioFadeOut: Double = 0.4,
) {
    /**
     * Returns a sanitized copy with all numeric settings clamped to safe finite ranges,
     * matching iOS `VideoBookendConfiguration.validated` 1:1.
     */
    fun validated(): VideoBookendConfiguration {
        val safeDuration = clamp(duration, MIN_DURATION_SEC, MAX_DURATION_SEC, DEFAULT_DURATION_SEC)
        val halfDuration = safeDuration / 2.0
        val sanitizedExt = audioFileExtension.filter { it.isLetterOrDigit() }.ifEmpty { "m4a" }
        return copy(
            duration = safeDuration,
            animationDuration = clamp(animationDuration, 0.1, halfDuration, 0.4),
            logoSize = clamp(logoSize, 0.08, 0.6, 0.24),
            imageScale = clamp(imageScale, 0.5, 3.0, 1.0),
            imagePositionX = clamp(imagePositionX, -1.0, 1.0, 0.0),
            imagePositionY = clamp(imagePositionY, -1.0, 1.0, 0.0),
            blur = clamp(blur, 0.0, 40.0, 0.0),
            darkOverlay = clamp(darkOverlay, 0.0, 1.0, 0.25),
            audioFileExtension = sanitizedExt,
            audioVolume = clamp(audioVolume, 0.0, 1.0, 1.0),
            audioFadeIn = clamp(audioFadeIn, 0.0, halfDuration, 0.0),
            audioFadeOut = clamp(audioFadeOut, 0.0, halfDuration, 0.0),
            title = title.copy(
                fontSize = clamp(title.fontSize, 20.0, 200.0, 96.0),
                weight = clamp(title.weight, -1.0, 1.0, 0.6),
            ),
            subtitle = subtitle.copy(
                fontSize = clamp(subtitle.fontSize, 16.0, 120.0, 42.0),
                weight = clamp(subtitle.weight, -1.0, 1.0, 0.6),
            ),
        )
    }

    /**
     * Strips audio settings so video-only render caching can reuse rendered MP4s across audio edits.
     */
    fun visualOnly(): VideoBookendConfiguration = validated().copy(
        audioData = null,
        audioFileExtension = "m4a",
        audioVolume = 1.0,
        audioFadeIn = 0.0,
        audioFadeOut = 0.0,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoBookendConfiguration) return false
        return template == other.template &&
            duration == other.duration &&
            title == other.title &&
            subtitle == other.subtitle &&
            logoData.contentEqualsNullable(other.logoData) &&
            logoSize == other.logoSize &&
            layout == other.layout &&
            background == other.background &&
            backgroundColor == other.backgroundColor &&
            gradientColor == other.gradientColor &&
            gradientDirection == other.gradientDirection &&
            backgroundImageData.contentEqualsNullable(other.backgroundImageData) &&
            imageAspectFill == other.imageAspectFill &&
            imageScale == other.imageScale &&
            imagePositionX == other.imagePositionX &&
            imagePositionY == other.imagePositionY &&
            blur == other.blur &&
            darkOverlay == other.darkOverlay &&
            primaryColor == other.primaryColor &&
            secondaryColor == other.secondaryColor &&
            entrance == other.entrance &&
            exit == other.exit &&
            animationDuration == other.animationDuration &&
            audioData.contentEqualsNullable(other.audioData) &&
            audioFileExtension == other.audioFileExtension &&
            audioVolume == other.audioVolume &&
            audioFadeIn == other.audioFadeIn &&
            audioFadeOut == other.audioFadeOut
    }

    override fun hashCode(): Int {
        var result = template.hashCode()
        result = 31 * result + duration.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + subtitle.hashCode()
        result = 31 * result + (logoData?.contentHashCode() ?: 0)
        result = 31 * result + logoSize.hashCode()
        result = 31 * result + layout.hashCode()
        result = 31 * result + background.hashCode()
        result = 31 * result + backgroundColor.hashCode()
        result = 31 * result + gradientColor.hashCode()
        result = 31 * result + gradientDirection.hashCode()
        result = 31 * result + (backgroundImageData?.contentHashCode() ?: 0)
        result = 31 * result + imageAspectFill.hashCode()
        result = 31 * result + imageScale.hashCode()
        result = 31 * result + imagePositionX.hashCode()
        result = 31 * result + imagePositionY.hashCode()
        result = 31 * result + blur.hashCode()
        result = 31 * result + darkOverlay.hashCode()
        result = 31 * result + (primaryColor?.hashCode() ?: 0)
        result = 31 * result + (secondaryColor?.hashCode() ?: 0)
        result = 31 * result + entrance.hashCode()
        result = 31 * result + exit.hashCode()
        result = 31 * result + animationDuration.hashCode()
        result = 31 * result + (audioData?.contentHashCode() ?: 0)
        result = 31 * result + audioFileExtension.hashCode()
        result = 31 * result + audioVolume.hashCode()
        result = 31 * result + audioFadeIn.hashCode()
        result = 31 * result + audioFadeOut.hashCode()
        return result
    }

    companion object {
        const val MIN_DURATION_SEC: Double = 1.0
        const val MAX_DURATION_SEC: Double = 10.0
        const val DEFAULT_DURATION_SEC: Double = 3.0
        const val DURATION_STEP_SEC: Double = 0.5

        private fun clamp(value: Double, low: Double, high: Double, fallback: Double): Double =
            if (value.isFinite()) value.coerceIn(low, high) else fallback

        private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean = when {
            this === other -> true
            this == null || other == null -> false
            else -> this.contentEquals(other)
        }
    }
}
