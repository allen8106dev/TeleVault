package com.allen.televault.data.repository

/** Per-process bandwidth guard for visible legacy images that have no thumbnail. */
class ThumbnailFallbackBudget(
    private val perFileLimit: Long = MAX_FILE_BYTES,
    private val totalLimit: Long = MAX_SESSION_BYTES,
) {
    private var reserved = 0L

    @Synchronized fun reserve(bytes: Long): Boolean {
        if (bytes !in 1..perFileLimit || bytes > totalLimit - reserved) return false
        reserved += bytes
        return true
    }

    @Synchronized fun usedBytes(): Long = reserved

    companion object {
        const val MAX_FILE_BYTES = 8L * 1024 * 1024
        const val MAX_SESSION_BYTES = 16L * 1024 * 1024
    }
}
