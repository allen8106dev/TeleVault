package com.allen.televault.data.repository

/** Limits Telegram's re-downloadable local copies without touching its account database. */
internal object TelegramCacheCleanupPolicy {
    const val TARGET_BYTES = 128L * 1024 * 1024
    const val TTL_SECONDS = 0
    const val IMMUNITY_SECONDS = 0
    const val CHECK_INTERVAL_MILLIS = 6L * 60 * 60 * 1000
}
