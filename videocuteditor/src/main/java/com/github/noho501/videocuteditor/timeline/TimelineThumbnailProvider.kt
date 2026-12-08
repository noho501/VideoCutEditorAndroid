package com.github.noho501.videocuteditor.timeline

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes and caches scaled timeline thumbnails asynchronously while reusing a single
 * [MediaMetadataRetriever] instance to avoid reopening the video for every visible tile.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TimelineThumbnailProvider(
    context: Context,
    private val videoUri: Uri,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val appContext = context.applicationContext
    private val released = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private var retriever: MediaMetadataRetriever? = null

    private val cache = object : LruCache<Int, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    suspend fun thumbnail(timeSec: Double, cacheKey: Int? = null): Bitmap? {
        if (released.get()) return null
        val key = cacheKey ?: (timeSec * 10.0).roundToInt()
        cache.get(key)?.let { return it }

        val requestGeneration = generation.get()
        return withContext(decodeDispatcher) {
            if (released.get() || requestGeneration != generation.get()) return@withContext null
            cache.get(key)?.let { return@withContext it }

            try {
                val activeRetriever = ensureRetriever() ?: return@withContext null
                val timeUs = (max(0.0, timeSec) * 1_000_000.0).toLong()
                val bitmap = activeRetriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    MAX_THUMBNAIL_EDGE_PX,
                    MAX_THUMBNAIL_EDGE_PX,
                ) ?: return@withContext null

                if (released.get() || requestGeneration != generation.get()) {
                    bitmap.recycle()
                    return@withContext null
                }

                trimCountIfNeeded()
                cache.put(key, bitmap)
                bitmap
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun cancelPendingRequests() {
        generation.incrementAndGet()
    }

    fun clearCache() {
        cache.evictAll()
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        generation.incrementAndGet()
        cache.evictAll()
        runCatching { retriever?.release() }
        retriever = null
    }

    private fun ensureRetriever(): MediaMetadataRetriever? {
        retriever?.let { return it }
        return runCatching {
            MediaMetadataRetriever().apply {
                setDataSource(appContext, videoUri)
            }.also { retriever = it }
        }.getOrNull()
    }

    private fun trimCountIfNeeded() {
        val snapshot = cache.snapshot()
        if (snapshot.size >= MAX_CACHE_COUNT) {
            snapshot.keys.firstOrNull()?.let { cache.remove(it) }
        }
    }

    companion object {
        private const val MAX_THUMBNAIL_EDGE_PX = 288
        private const val MAX_CACHE_COUNT = 96
        private const val MAX_CACHE_BYTES = 24 * 1024 * 1024
    }
}
