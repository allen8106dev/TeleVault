package com.allen.televault.data.repository

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.max

data class BackupSpeedStats(
    val currentBytesPerSecond: Long = 0,
    val averageBytesPerSecond: Long = 0,
    val filesPerMinute: Int = 0,
    val uploadedBytes: Long = 0,
    val estimatedRemainingSeconds: Long? = null,
)

/** Tracks measured bytes from TDLib progress and confirmed completed files for one active batch. */
class BackupThroughput(private val windowMillis: Long = 15_000) {
    private data class Sample(val at: Long, val bytes: Long)
    private val samples = ArrayDeque<Sample>()
    private var startedAt: Long? = null
    private var completedFiles = 0
    private var completedBytes = 0L

    fun start(now: Long = System.currentTimeMillis()) {
        if (startedAt == null) startedAt = now
    }

    fun progress(bytes: Long, now: Long = System.currentTimeMillis()): BackupSpeedStats {
        start(now)
        samples.addLast(Sample(now, max(0, bytes)))
        while (samples.size > 1 && now - samples.first().at > windowMillis) samples.removeFirst()
        return snapshot(now)
    }

    fun completed(bytes: Long, now: Long = System.currentTimeMillis()): BackupSpeedStats {
        start(now)
        completedFiles++
        completedBytes += max(0, bytes)
        samples.addLast(Sample(now, completedBytes))
        while (samples.size > 1 && now - samples.first().at > windowMillis) samples.removeFirst()
        return snapshot(now)
    }

    fun snapshot(now: Long = System.currentTimeMillis()): BackupSpeedStats {
        val first = samples.firstOrNull()
        val last = samples.lastOrNull()
        val elapsed = (now - (startedAt ?: now)).coerceAtLeast(0)
        val current = if (first != null && last != null && last.at > first.at)
            ((last.bytes - first.bytes).coerceAtLeast(0) * 1000 / (last.at - first.at)).coerceAtLeast(0) else 0
        val average = if (elapsed > 0) completedBytes * 1000 / elapsed else 0
        val fpm = if (elapsed > 0) (completedFiles * 60_000L / elapsed).toInt() else 0
        return BackupSpeedStats(current, average, fpm, completedBytes, null)
    }
}

/** Favor small files while ensuring older queued items cannot be postponed indefinitely. */
object BackupQueueScheduling {
    fun order(items: List<BackupQueueItem>, now: Long, agingMillis: Long = 6 * 60 * 60 * 1000L): List<BackupQueueItem> =
        items.sortedWith(compareBy<BackupQueueItem> { if (now - it.createdAt >= agingMillis) 0 else 1 }
            .thenBy { if (now - it.createdAt >= agingMillis) it.createdAt else Long.MAX_VALUE }
            .thenBy { it.bytes }
            .thenBy { it.createdAt })
}

object BackupCooldown {
    fun canSend(nowMillis: Long, cooldownUntilMillis: Long): Boolean = nowMillis >= cooldownUntilMillis
}

/** One permit preserves the existing serialized Telegram operation path until live benchmarks justify more. */
class BoundedOperationGate(maxConcurrent: Int = 1) {
    private val permits = Semaphore(maxConcurrent.also { require(it > 0) })
    suspend fun <T> withPermit(block: suspend () -> T): T = permits.withPermit { block() }
}

data class BackupQueueItem(val id: String, val bytes: Long, val createdAt: Long, val video: Boolean)
