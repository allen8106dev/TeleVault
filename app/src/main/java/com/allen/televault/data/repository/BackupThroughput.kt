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
    fun resumeDelayMillis(remainingMillis: Long): Long? = remainingMillis.takeIf { it > 0 }
    fun isActive(raw: String?, remainingMillis: Long?): Boolean =
        raw != null && raw != "unknown" && deadline(raw) != null && (remainingMillis ?: 0L) > 0L

    /** Stored in the existing account cooldown metadata row; old epoch-only values remain readable. */
    fun encode(seconds: Long, wallNow: Long, elapsedNow: Long, bootCount: Int): String {
        val duration = seconds.coerceIn(1, 604_800) * 1_000
        return "v2|${wallNow + duration}|${elapsedNow + duration}|$bootCount|$duration"
    }

    fun extend(raw: String?, seconds: Long, wallNow: Long, elapsedNow: Long, bootCount: Int): String {
        val requestedMillis = seconds.coerceIn(1, 604_800) * 1_000
        val existingMillis = if (raw == "unknown") 0 else deadline(raw)?.let {
            remainingMillis(it, wallNow, elapsedNow, bootCount)
        } ?: 0
        val duration = maxOf(requestedMillis, existingMillis)
        return encode((duration + 999) / 1_000, wallNow, elapsedNow, bootCount)
    }

    fun deadline(raw: String?): PersistedBackupCooldown? {
        if (raw == null) return null
        val fields = raw.split('|')
        if (fields.size == 5 && fields[0] == "v2") {
            val wall = fields[1].toLongOrNull() ?: return null
            val elapsed = fields[2].toLongOrNull() ?: return null
            val boot = fields[3].toIntOrNull() ?: return null
            val duration = fields[4].toLongOrNull()?.coerceAtLeast(0) ?: return null
            return PersistedBackupCooldown(wall, elapsed, boot, duration)
        }
        // Migrate the previously persisted epoch-millis representation in memory.
        val legacyDeadline = raw.toLongOrNull() ?: return null
        return PersistedBackupCooldown(legacyDeadline, null, null, 0)
    }

    fun remainingMillis(state: PersistedBackupCooldown, wallNow: Long, elapsedNow: Long, bootCount: Int): Long {
        val wallRemaining = state.wallDeadlineMillis - wallNow
        if (state.bootCount != null && state.bootCount != bootCount && state.durationMillis > 0)
            return maxOf(wallRemaining, state.durationMillis)
        val elapsedRemaining = if (state.bootCount == bootCount && state.elapsedDeadlineMillis != null)
            state.elapsedDeadlineMillis - elapsedNow else 0L
        return maxOf(wallRemaining, elapsedRemaining, 0L)
    }

    fun rebaseAfterReboot(state: PersistedBackupCooldown, wallNow: Long, elapsedNow: Long, bootCount: Int): String? =
        if (state.bootCount != null && state.bootCount != bootCount && state.durationMillis > 0)
            encode(state.durationMillis / 1_000, wallNow, elapsedNow, bootCount) else null

    fun formatCountdown(remainingMillis: Long): String {
        val totalSeconds = ((remainingMillis.coerceAtLeast(0) + 999) / 1_000)
        val hours = totalSeconds / 3_600
        val minutes = totalSeconds % 3_600 / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) "%02d:%02d:%02d".format(hours, minutes, seconds)
        else "%02d:%02d".format(totalSeconds / 60, seconds)
    }

    fun cardStatus(raw: String?, remainingMillis: Long?, manuallyPaused: Boolean, operation: String?): String? {
        if (raw == null || (raw != "unknown" && (remainingMillis ?: 0L) < 0)) return null
        return when {
            manuallyPaused -> "Backup is manually paused"
            raw == "unknown" -> "Waiting for Telegram"
            remainingMillis == 0L -> "Resuming backup\u2026"
            operation != null -> "Telegram temporarily limited this $operation"
            else -> "Uploads temporarily paused"
        }
    }

    fun automaticResumeText(raw: String?, remainingMillis: Long?, backupEnabled: Boolean, manuallyPaused: Boolean): String = when {
        manuallyPaused -> "Automatic resume is off while backup is manually paused."
        !backupEnabled -> "Automatic backup is off; no backup resume is scheduled."
        raw == "unknown" -> "Android will retry under its existing schedule; Telegram did not provide a reliable wait time."
        remainingMillis == 0L -> "The scheduler is checking eligible work. Android may defer uploads."
        else -> "TeleVault will check eligible work after this wait. Android may defer uploads."
    }
}

data class PersistedBackupCooldown(
    val wallDeadlineMillis: Long,
    val elapsedDeadlineMillis: Long?,
    val bootCount: Int?,
    val durationMillis: Long,
)

/** One permit preserves the existing serialized Telegram operation path until live benchmarks justify more. */
class BoundedOperationGate(maxConcurrent: Int = 1) {
    private val permits = Semaphore(maxConcurrent.also { require(it > 0) })
    suspend fun <T> withPermit(block: suspend () -> T): T = permits.withPermit { block() }
}

data class BackupQueueItem(val id: String, val bytes: Long, val createdAt: Long, val video: Boolean)
