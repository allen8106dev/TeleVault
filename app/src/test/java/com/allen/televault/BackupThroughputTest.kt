package com.allen.televault

import com.allen.televault.data.repository.BackupCooldown
import com.allen.televault.data.repository.BackupQueueItem
import com.allen.televault.data.repository.BackupQueueScheduling
import com.allen.televault.data.repository.BackupThroughput
import com.allen.televault.data.repository.BoundedOperationGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupThroughputTest {
    @Test fun defaultOperationGateNeverExceedsOneActiveRequest() = runBlocking {
        val gate = BoundedOperationGate()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        (1..20).map {
            async(Dispatchers.Default) {
                gate.withPermit {
                    val now = active.incrementAndGet()
                    maximum.updateAndGet { old -> maxOf(old, now) }
                    delay(2)
                    active.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, maximum.get())
    }

    @Test fun smallFilesGoFirstAndAgedItemsAreNotStarved() {
        val now = 10_000_000L
        val items = listOf(
            BackupQueueItem("video", 50_000_000, now - 1_000, true),
            BackupQueueItem("small", 100_000, now - 2_000, false),
            BackupQueueItem("aged-video", 100_000_000, now - 7 * 60 * 60 * 1000, true),
        )
        assertEquals(listOf("aged-video", "small", "video"), BackupQueueScheduling.order(items, now).map { it.id })
    }

    @Test fun throughputReportsRatesOnlyFromObservedSamplesAndConfirmedCompletions() {
        val tracker = BackupThroughput().also { it.start(1_000) }
        tracker.progress(100_000, 2_000)
        val active = tracker.progress(300_000, 3_000)
        assertEquals(200_000L, active.currentBytesPerSecond)
        assertEquals(0L, active.uploadedBytes)
        val finished = tracker.completed(300_000, 4_000)
        assertEquals(300_000L, finished.uploadedBytes)
        assertEquals(20, finished.filesPerMinute)
    }

    @Test fun cooldownBlocksUntilRequestedDeadlineAndAllowsResumeAfterward() {
        assertFalse(BackupCooldown.canSend(9_999, 10_000))
        assertTrue(BackupCooldown.canSend(10_000, 10_000))
        assertTrue(BackupCooldown.canSend(10_001, 10_000))
    }
}
