package com.github.noho501.videocuteditor.storage

import android.content.Context
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import java.io.File
import java.io.IOException

/**
 * Persists the most recent Intro and Outro configurations internally under
 * `<filesDir>/VideoCutEditor/BookendPreferences/` (matching iOS `VideoBookendPreferences`).
 *
 * Explicitly writing `null` records removal so a previously saved configuration does not reappear.
 */
object VideoBookendPreferences {

    private const val PREFERENCES_SUBDIR = "VideoCutEditor/BookendPreferences"

    fun load(context: Context, isIntro: Boolean): VideoBookendConfiguration? =
        loadFromDirectory(preferencesDirectory(context), isIntro)

    fun save(context: Context, configuration: VideoBookendConfiguration?, isIntro: Boolean) {
        saveToDirectory(preferencesDirectory(context), configuration, isIntro)
    }

    internal fun loadFromDirectory(directory: File, isIntro: Boolean): VideoBookendConfiguration? {
        val file = preferenceFile(directory, isIntro)
        if (!file.exists()) return null
        val json = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return VideoBookendJsonCodec.decode(json)
    }

    @Throws(IOException::class)
    internal fun saveToDirectory(
        directory: File,
        configuration: VideoBookendConfiguration?,
        isIntro: Boolean,
    ) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create bookend preferences directory: ${directory.path}")
        }
        val target = preferenceFile(directory, isIntro)
        val temp = File(directory, "${target.name}.tmp")
        val payload = VideoBookendJsonCodec.encode(configuration?.validated())
        temp.writeText(payload, Charsets.UTF_8)
        if (target.exists() && !target.delete()) {
            // Fall back to direct overwrite if atomic delete fails on older filesystems.
            target.writeText(payload, Charsets.UTF_8)
            temp.delete()
            return
        }
        if (!temp.renameTo(target)) {
            target.writeText(payload, Charsets.UTF_8)
            temp.delete()
        }
    }

    private fun preferencesDirectory(context: Context): File =
        File(context.applicationContext.filesDir, PREFERENCES_SUBDIR)

    private fun preferenceFile(directory: File, isIntro: Boolean): File =
        File(directory, if (isIntro) "intro.json" else "outro.json")
}
