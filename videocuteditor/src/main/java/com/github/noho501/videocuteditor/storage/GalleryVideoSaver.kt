package com.github.noho501.videocuteditor.storage

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Persists an exported MP4 file into the device's public video Gallery.
 */
interface GalleryVideoSaver {
    suspend fun saveToGallery(sourceFile: File): Result<Unit>
}

class MediaStoreGalleryVideoSaver(context: Context) : GalleryVideoSaver {

    private val appContext = context.applicationContext

    override suspend fun saveToGallery(sourceFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceFile.exists()) {
                throw IOException("Exported video file does not exist.")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveWithScopedMediaStore(sourceFile)
            } else {
                saveLegacyApi28(sourceFile)
            }
        }
    }

    private fun saveWithScopedMediaStore(sourceFile: File) {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MOVIES}/VideoCutEditor"
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Unable to create MediaStore entry for exported video.")

        try {
            resolver.openOutputStream(itemUri)?.use { output ->
                sourceFile.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("Unable to open MediaStore output stream.")

            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)
        } catch (error: Throwable) {
            resolver.delete(itemUri, null, null)
            throw error
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyApi28(sourceFile: File) {
        val moviesDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            "VideoCutEditor"
        )
        if (!moviesDir.exists() && !moviesDir.mkdirs()) {
            throw IOException("Unable to create Movies/VideoCutEditor directory.")
        }
        val destination = File(moviesDir, sourceFile.name)
        sourceFile.copyTo(destination, overwrite = true)
        MediaScannerConnection.scanFile(
            appContext,
            arrayOf(destination.absolutePath),
            arrayOf("video/mp4"),
            null,
        )
    }
}
