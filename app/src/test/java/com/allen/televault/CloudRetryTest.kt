package com.allen.televault

import com.allen.televault.data.repository.CloudRetry
import com.allen.televault.domain.model.CloudOperationException
import com.allen.televault.telegram.client.TelegramException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CloudRetryTest {
    @Test fun missingTelegramMessageIsMarkedAsAStaleCloudReference() {
        assertTrue(TelegramException(404).resourceMissing)
        assertFalse(TelegramException(403).resourceMissing)
    }

    @Test fun recoverableReadRetriesAndReturnsRecoveredValue() = runBlocking {
        var attempts = 0
        val value = CloudRetry.run(pause = {}) {
            if (++attempts == 1) throw java.io.IOException("temporary network issue")
            "thumbnail"
        }
        assertEquals("thumbnail", value)
        assertEquals(2, attempts)
    }

    @Test fun permanentlyUnavailableReferenceIsNotRetried() = runBlocking {
        var attempts = 0
        val error = assertThrows(CloudOperationException::class.java) {
            runBlocking { CloudRetry.run(pause = {}) {
                attempts++
                throw CloudOperationException("Message unavailable", transient = false)
            } }
        }
        assertEquals("Message unavailable", error.message)
        assertEquals(1, attempts)
    }

    @Test fun transientFailureStopsAtBoundedAttemptLimit() = runBlocking {
        var attempts = 0
        assertThrows(java.io.IOException::class.java) {
            runBlocking { CloudRetry.run(pause = {}) {
                attempts++
                throw java.io.IOException("offline")
            } }
        }
        assertEquals(CloudRetry.MAX_ATTEMPTS, attempts)
    }

    @Test fun floodWaitIsNotRetriedAndCanBeRecordedByExistingCooldownPath() = runBlocking {
        var attempts = 0
        val error = assertThrows(CloudOperationException::class.java) {
            runBlocking { CloudRetry.run(pause = {}) {
                attempts++
                throw CloudOperationException("Telegram wait", transient = true, retryAfterSeconds = 90, rateLimited = true)
            } }
        }
        assertTrue(error.rateLimited)
        assertEquals(90L, error.retryAfterSeconds)
        assertEquals(1, attempts)
    }
}
