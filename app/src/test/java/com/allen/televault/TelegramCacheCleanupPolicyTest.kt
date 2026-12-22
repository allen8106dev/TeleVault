package com.allen.televault

import com.allen.televault.data.repository.TelegramCacheCleanupPolicy
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramCacheCleanupPolicyTest {
    @Test fun onlyKnownLowStorageAllowsAutomaticCleanup() {
        assertTrue(!TelegramCacheCleanupPolicy.needsCleanup(0))
        assertTrue(!TelegramCacheCleanupPolicy.needsCleanup(-1))
        assertTrue(!TelegramCacheCleanupPolicy.needsCleanup(512L * 1024 * 1024 + 1))
        assertTrue(TelegramCacheCleanupPolicy.needsCleanup(512L * 1024 * 1024))
        assertTrue(TelegramCacheCleanupPolicy.needsCleanup(1))
    }

    @Test fun lowStorageCanBeRecheckedWithNoAgeOrImmunityDelay() {
        assertTrue(TelegramCacheCleanupPolicy.CHECK_INTERVAL_MILLIS <= 6L * 60 * 60 * 1000)
        assertTrue(TelegramCacheCleanupPolicy.TTL_SECONDS == 0)
        assertTrue(TelegramCacheCleanupPolicy.IMMUNITY_SECONDS == 0)
    }

    @Test fun cleanupTargetsAbout128MibOfTelegramFiles() {
        assertTrue(TelegramCacheCleanupPolicy.TARGET_BYTES == 128L * 1024 * 1024)
    }
}
