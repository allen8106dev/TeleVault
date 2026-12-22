package com.allen.televault.data.repository

/** Limits Telegram's re-downloadable local copies without touching its account database. */
internal object TelegramCacheCleanupPolicy {
    const val TARGET_BYTES = 128L * 1024 * 1024
    const val TTL_SECONDS = 0
    const val IMMUNITY_SECONDS = 0
    const val CHECK_INTERVAL_MILLIS = 6L * 60 * 60 * 1000
    private const val LOW_SPACE_BYTES = 512L * 1024 * 1024

    // File.usableSpace also returns zero when the volume cannot be queried.
    fun needsCleanup(usableBytes: Long) = usableBytes in 1..LOW_SPACE_BYTES
}
