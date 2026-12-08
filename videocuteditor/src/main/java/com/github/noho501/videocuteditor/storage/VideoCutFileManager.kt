package com.github.noho501.videocuteditor.storage

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Manages temporary exported MP4 files scoped strictly under `<cacheDir>/VideoCutEditor`.
 */
object VideoCutFileManager {

    private const val DIRECTORY_NAME = "VideoCutEditor"

    class FileOutsideManagedDirectoryException : IOException(
        "The file is outside the VideoCutEditor temporary directory."
    )

    fun baseDirectory(context: Context): File =
        File(context.cacheDir, DIRECTORY_NAME).canonicalFile

    @Throws(IOException::class)
    fun makeOutputFile(context: Context): File =
        makeOutputFile(baseDirectory(context))

    @Throws(IOException::class)
    fun makeOutputFile(baseDirectory: File): File {
        val managedDir = baseDirectory.canonicalFile
        if (!managedDir.exists() && !managedDir.mkdirs()) {
            throw IOException("Failed to create temporary directory: ${managedDir.path}")
        }
        return File(managedDir, "${UUID.randomUUID()}.mp4")
    }

    fun remove(context: Context, file: File): Result<Unit> =
        remove(baseDirectory(context), file)

    fun remove(baseDirectory: File, file: File): Result<Unit> = runCatching {
        if (!isManagedFile(baseDirectory, file)) {
            throw FileOutsideManagedDirectoryException()
        }
        if (!file.exists()) return@runCatching
        if (!file.deleteRecursively()) {
            throw IOException("Failed to delete file: ${file.path}")
        }
    }

    fun clearTemporaryFiles(context: Context): Result<Unit> =
        clearTemporaryFiles(baseDirectory(context))

    fun clearTemporaryFiles(baseDirectory: File): Result<Unit> = runCatching {
        val managedDir = baseDirectory.canonicalFile
        if (!managedDir.exists()) return@runCatching
        if (!managedDir.deleteRecursively()) {
            throw IOException("Failed to clear temporary directory: ${managedDir.path}")
        }
    }

    private fun isManagedFile(baseDirectory: File, candidate: File): Boolean {
        val basePath = baseDirectory.canonicalFile.path
        val candidatePath = candidate.canonicalFile.path
        return candidatePath == basePath || candidatePath.startsWith(basePath + File.separator)
    }
}
