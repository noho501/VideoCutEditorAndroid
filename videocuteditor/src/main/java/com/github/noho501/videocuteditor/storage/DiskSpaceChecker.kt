package com.github.noho501.videocuteditor.storage

import android.os.StatFs
import java.io.File
import kotlin.math.max

/**
 * Verifies whether sufficient free disk space is available before starting an export.
 */
interface DiskSpaceChecker {
    fun hasEnoughSpace(directory: File, estimatedOutputBytes: Long): Boolean
}

class StatFsDiskSpaceChecker : DiskSpaceChecker {

    override fun hasEnoughSpace(directory: File, estimatedOutputBytes: Long): Boolean {
        val target = existingAncestor(directory) ?: return true
        val availableBytes = runCatching { StatFs(target.path).availableBytes }.getOrNull()
            ?: return true
        val requiredBytes = max((estimatedOutputBytes * 3L) / 2L, MIN_FREE_BYTES)
        return availableBytes > requiredBytes
    }

    private fun existingAncestor(file: File): File? {
        var current: File? = file
        while (current != null && !current.exists()) {
            current = current.parentFile
        }
        return current
    }

    companion object {
        private const val MIN_FREE_BYTES: Long = 32L * 1024L * 1024L
    }
}
