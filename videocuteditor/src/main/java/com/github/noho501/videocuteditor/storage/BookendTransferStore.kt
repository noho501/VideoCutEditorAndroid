package com.github.noho501.videocuteditor.storage

import android.content.Context
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import java.io.File
import java.util.UUID

/**
 * Safely transfers [VideoBookendConfiguration] payloads containing raw image/audio bytes
 * across Activity boundaries without triggering Android Binder's 1MB TransactionTooLargeException.
 */
object BookendTransferStore {

    private const val TRANSFER_SUBDIR = "transfers"

    /**
     * Serializes [configuration] into a managed temporary file and returns its opaque token.
     */
    fun write(context: Context, configuration: VideoBookendConfiguration?): String {
        val dir = transferDirectory(context)
        dir.mkdirs()
        val token = UUID.randomUUID().toString()
        val file = File(dir, "$token.json")
        file.writeText(VideoBookendJsonCodec.encode(configuration), Charsets.UTF_8)
        return token
    }

    /**
     * Reads the stored configuration for [token] without deleting it.
     */
    fun read(context: Context, token: String?): VideoBookendConfiguration? {
        val file = fileForToken(context, token) ?: return null
        if (!file.exists()) return null
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return VideoBookendJsonCodec.decode(raw)
    }

    /**
     * Reads and immediately removes the temporary transfer file for [token].
     */
    fun consume(context: Context, token: String?): VideoBookendConfiguration? {
        val file = fileForToken(context, token) ?: return null
        if (!file.exists()) return null
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        runCatching { file.delete() }
        return raw?.let(VideoBookendJsonCodec::decode)
    }

    fun delete(context: Context, token: String?) {
        fileForToken(context, token)?.let { runCatching { it.delete() } }
    }

    private fun transferDirectory(context: Context): File =
        File(VideoCutFileManager.baseDirectory(context), TRANSFER_SUBDIR)

    private fun fileForToken(context: Context, token: String?): File? {
        if (token.isNullOrBlank()) return null
        val sanitized = token.filter { it.isLetterOrDigit() || it == '-' }
        if (sanitized.isEmpty()) return null
        return File(transferDirectory(context), "$sanitized.json")
    }
}
