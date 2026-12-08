package com.github.noho501.videocuteditor.storage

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
import java.util.Base64

/**
 * Pure-Kotlin JSON serializer/deserializer for [VideoBookendConfiguration].
 * Avoids Android-only org.json runtime dependencies so it works identically on Android API 28+
 * and local JVM unit tests without extra third-party libraries.
 */
object VideoBookendJsonCodec {

    fun encode(configuration: VideoBookendConfiguration?): String {
        if (configuration == null) return "null"
        val c = configuration.validated()
        return buildString {
            append('{')
            field("template", c.template.rawValue, first = true)
            field("duration", c.duration)
            fieldRaw("title", encodeText(c.title))
            fieldRaw("subtitle", encodeText(c.subtitle))
            fieldNullableBytes("logoData", c.logoData)
            field("logoSize", c.logoSize)
            field("layout", c.layout.rawValue)
            field("background", c.background.rawValue)
            fieldRaw("backgroundColor", encodeColor(c.backgroundColor))
            fieldRaw("gradientColor", encodeColor(c.gradientColor))
            field("gradientDirection", c.gradientDirection.rawValue)
            fieldNullableBytes("backgroundImageData", c.backgroundImageData)
            field("imageAspectFill", c.imageAspectFill)
            field("imageScale", c.imageScale)
            field("imagePositionX", c.imagePositionX)
            field("imagePositionY", c.imagePositionY)
            field("blur", c.blur)
            field("darkOverlay", c.darkOverlay)
            fieldRaw("primaryColor", c.primaryColor?.let(::encodeColor) ?: "null")
            fieldRaw("secondaryColor", c.secondaryColor?.let(::encodeColor) ?: "null")
            field("entrance", c.entrance.rawValue)
            field("exit", c.exit.rawValue)
            field("animationDuration", c.animationDuration)
            fieldNullableBytes("audioData", c.audioData)
            field("audioFileExtension", c.audioFileExtension)
            field("audioVolume", c.audioVolume)
            field("audioFadeIn", c.audioFadeIn)
            field("audioFadeOut", c.audioFadeOut)
            append('}')
        }
    }

    fun decode(json: String?): VideoBookendConfiguration? {
        if (json.isNullOrBlank()) return null
        val parsed = runCatching { MiniJsonParser(json).parseValue() }.getOrNull() ?: return null
        @Suppress("UNCHECKED_CAST")
        val map = parsed as? Map<String, Any?> ?: return null
        val defaults = VideoBookendConfiguration()
        return VideoBookendConfiguration(
            template = VideoBookendTemplate.fromRawValue(map.string("template")),
            duration = map.double("duration", defaults.duration),
            title = decodeText(map.obj("title"), defaults.title),
            subtitle = decodeText(map.obj("subtitle"), defaults.subtitle),
            logoData = map.bytes("logoData"),
            logoSize = map.double("logoSize", defaults.logoSize),
            layout = VideoBookendLayout.fromRawValue(map.string("layout")),
            background = VideoBookendBackground.fromRawValue(map.string("background")),
            backgroundColor = decodeColor(map.obj("backgroundColor")) ?: defaults.backgroundColor,
            gradientColor = decodeColor(map.obj("gradientColor")) ?: defaults.gradientColor,
            gradientDirection = VideoBookendGradient.fromRawValue(map.string("gradientDirection")),
            backgroundImageData = map.bytes("backgroundImageData"),
            imageAspectFill = map.bool("imageAspectFill", defaults.imageAspectFill),
            imageScale = map.double("imageScale", defaults.imageScale),
            imagePositionX = map.double("imagePositionX", defaults.imagePositionX),
            imagePositionY = map.double("imagePositionY", defaults.imagePositionY),
            blur = map.double("blur", defaults.blur),
            darkOverlay = map.double("darkOverlay", defaults.darkOverlay),
            primaryColor = decodeColor(map.obj("primaryColor")),
            secondaryColor = decodeColor(map.obj("secondaryColor")),
            entrance = VideoBookendEffect.fromRawValue(map.string("entrance")),
            exit = VideoBookendEffect.fromRawValue(map.string("exit")),
            animationDuration = map.double("animationDuration", defaults.animationDuration),
            audioData = map.bytes("audioData"),
            audioFileExtension = map.string("audioFileExtension") ?: defaults.audioFileExtension,
            audioVolume = map.double("audioVolume", defaults.audioVolume),
            audioFadeIn = map.double("audioFadeIn", defaults.audioFadeIn),
            audioFadeOut = map.double("audioFadeOut", defaults.audioFadeOut),
        ).validated()
    }

    private fun encodeText(t: VideoBookendText): String = buildString {
        append('{')
        field("text", t.text, first = true)
        field("isVisible", t.isVisible)
        field("font", t.font.rawValue)
        field("fontSize", t.fontSize)
        field("weight", t.weight)
        fieldRaw("color", encodeColor(t.color))
        field("alignment", t.alignment.rawValue)
        field("shadow", t.shadow)
        append('}')
    }

    private fun decodeText(map: Map<String, Any?>?, fallback: VideoBookendText): VideoBookendText {
        if (map == null) return fallback
        return VideoBookendText(
            text = map.string("text") ?: fallback.text,
            isVisible = map.bool("isVisible", fallback.isVisible),
            font = VideoBookendFont.fromRawValue(map.string("font")),
            fontSize = map.double("fontSize", fallback.fontSize),
            weight = map.double("weight", fallback.weight),
            color = decodeColor(map.obj("color")) ?: fallback.color,
            alignment = VideoBookendAlignment.fromRawValue(map.string("alignment")),
            shadow = map.bool("shadow", fallback.shadow),
        )
    }

    private fun encodeColor(c: VideoBookendColor): String = buildString {
        append('{')
        field("red", c.red, first = true)
        field("green", c.green)
        field("blue", c.blue)
        field("alpha", c.alpha)
        append('}')
    }

    private fun decodeColor(map: Map<String, Any?>?): VideoBookendColor? {
        if (map == null) return null
        val r = (map["red"] as? Number)?.toDouble() ?: return null
        val g = (map["green"] as? Number)?.toDouble() ?: return null
        val b = (map["blue"] as? Number)?.toDouble() ?: return null
        val a = (map["alpha"] as? Number)?.toDouble() ?: 1.0
        return VideoBookendColor(red = r, green = g, blue = b, alpha = a)
    }

    private fun StringBuilder.field(name: String, value: String, first: Boolean = false) {
        if (!first) append(',')
        appendQuoted(name)
        append(':')
        appendQuoted(value)
    }

    private fun StringBuilder.field(name: String, value: Double, first: Boolean = false) {
        if (!first) append(',')
        appendQuoted(name)
        append(':')
        append(if (value.isFinite()) value.toString() else "0.0")
    }

    private fun StringBuilder.field(name: String, value: Boolean, first: Boolean = false) {
        if (!first) append(',')
        appendQuoted(name)
        append(':')
        append(value)
    }

    private fun StringBuilder.fieldRaw(name: String, rawJson: String, first: Boolean = false) {
        if (!first) append(',')
        appendQuoted(name)
        append(':')
        append(rawJson)
    }

    private fun StringBuilder.fieldNullableBytes(name: String, data: ByteArray?) {
        append(',')
        appendQuoted(name)
        append(':')
        if (data == null) {
            append("null")
        } else {
            appendQuoted(Base64.getEncoder().encodeToString(data))
        }
    }

    private fun StringBuilder.appendQuoted(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

    private fun Map<String, Any?>.string(key: String): String? = this[key] as? String

    private fun Map<String, Any?>.double(key: String, default: Double): Double =
        (this[key] as? Number)?.toDouble() ?: default

    private fun Map<String, Any?>.bool(key: String, default: Boolean): Boolean =
        (this[key] as? Boolean) ?: default

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.obj(key: String): Map<String, Any?>? =
        this[key] as? Map<String, Any?>

    private fun Map<String, Any?>.bytes(key: String): ByteArray? {
        val encoded = this[key] as? String ?: return null
        return runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
    }

    private class MiniJsonParser(private val source: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= source.length) return null
            return when (source[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peek('}')) {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (peek(',')) {
                    pos++
                } else {
                    expect('}')
                    break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peek(']')) {
                pos++
                return list
            }
            while (true) {
                list += parseValue()
                skipWhitespace()
                if (peek(',')) {
                    pos++
                } else {
                    expect(']')
                    break
                }
            }
            return list
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < source.length) {
                val ch = source[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    if (pos >= source.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = source[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = source.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseBoolean(): Boolean = when {
            source.startsWith("true", pos) -> {
                pos += 4; true
            }
            source.startsWith("false", pos) -> {
                pos += 5; false
            }
            else -> throw IllegalArgumentException("Invalid boolean at $pos")
        }

        private fun parseNull(): Any? {
            if (source.startsWith("null", pos)) {
                pos += 4
                return null
            }
            throw IllegalArgumentException("Invalid null at $pos")
        }

        private fun parseNumber(): Double {
            val start = pos
            while (pos < source.length && source[pos] in "0123456789+-.eE") {
                pos++
            }
            return source.substring(start, pos).toDouble()
        }

        private fun skipWhitespace() {
            while (pos < source.length && source[pos].isWhitespace()) pos++
        }

        private fun peek(expected: Char): Boolean = pos < source.length && source[pos] == expected

        private fun expect(expected: Char) {
            if (pos >= source.length || source[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos++
        }
    }
}
