package com.allen.televault.feature.backup

import com.allen.televault.data.preferences.BackupPreferences
import com.allen.televault.data.repository.BackupCooldown
import com.allen.televault.domain.model.TransferState

enum class BackupControlAction { PAUSE, RESUME }

data class BackupTransferItem(
    val id: String,
    val accountId: Long,
    val chatId: Long,
    val direction: String,
    val state: String,
    val name: String,
    val sourceUri: String,
    val mimeType: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val cloudKey: String?,
    val sha256: String?,
    val pendingMessageId: Long?,
    val createdAt: Long,
    val error: String?,
    val originalCreatedAt: Long,
)

/** Pure presentation rules shared by the Backup screen and regression tests. */
object BackupPresentation {
    /** Only a finished scan and verified completion of every discovered item can report success. */
    internal fun libraryStatus(
        counts: com.allen.televault.data.local.BackupCounts,
        activity: String, waitConditions: String, fullAccess: Boolean,
    ): String = when {
        counts.failed > 0 -> if (counts.failed == 1) "1 item needs attention" else "${counts.failed} items need attention"
        activity.startsWith("Discovering") || activity.startsWith("Discovery:") -> "Checking photos"
        counts.uploading > 0 -> "Backing up ${counts.completed.coerceIn(0, counts.eligible.coerceAtLeast(0))} of ${counts.eligible}"
        counts.pending > 0 -> if (waitConditions.isBlank()) "Waiting to upload" else "Waiting for $waitConditions"
        activity.startsWith("Scan finished") && counts.eligible == 0 -> "No new photos"
        activity.startsWith("Scan finished") && counts.completed == counts.eligible ->
            if (fullAccess) "Up to date" else "Selected media up to date"
        activity.startsWith("No automatic backup scan") || activity.startsWith("No backup scan") -> "Ready to back up"
        activity.startsWith("Waiting for") -> "Waiting to continue"
        activity.startsWith("Backing up") -> "Finishing backup"
        else -> "Backup interrupted"
    }

    fun configuredForCurrentStorage(backup: BackupPreferences, account: Long, chat: Long?): Boolean =
        account != 0L && chat != null && backup.account == account && backup.chat == chat

    fun enabledForCurrentStorage(backup: BackupPreferences, account: Long, chat: Long?): Boolean =
        backup.enabled && configuredForCurrentStorage(backup, account, chat)

    fun cooldownVisible(
        stateAccount: Long,
        currentAccount: Long,
        raw: String?,
        remainingMillis: Long?,
    ): Boolean = stateAccount != 0L && stateAccount == currentAccount &&
        BackupCooldown.isActive(raw, remainingMillis)

    fun controlAction(enabled: Boolean, paused: Boolean, pending: Int, uploading: Int): BackupControlAction? {
        if (!enabled || pending + uploading <= 0) return null
        return if (paused) BackupControlAction.RESUME else BackupControlAction.PAUSE
    }

    fun pausedAfter(action: BackupControlAction): Boolean = action == BackupControlAction.PAUSE

    fun etaLabel(remainingFiles: Int, filesPerMinute: Int): String? {
        if (remainingFiles <= 0) return null
        if (filesPerMinute <= 0) return "Calculating…"
        val seconds = (remainingFiles.toLong() * 60 + filesPerMinute - 1) / filesPerMinute
        if (seconds < 60) return "<1 min"
        val minutes = (seconds + 59) / 60
        val hours = minutes / 60
        val remainder = minutes % 60
        return when {
            hours == 0L -> "$minutes min"
            remainder == 0L -> "$hours hr"
            else -> "$hours hr $remainder min"
        }
    }

    fun currentUpload(transfers: List<BackupTransferItem>): BackupTransferItem? = transfers.firstOrNull {
        it.direction == "UPLOAD" && it.state in setOf(
            TransferState.PREPARING.name,
            TransferState.UPLOADING.name,
            TransferState.VERIFYING.name,
        )
    }

    fun currentFileLabel(transfer: BackupTransferItem): String = when (transfer.state) {
        TransferState.PREPARING.name -> "Preparing: ${transfer.name}"
        TransferState.VERIFYING.name -> "Verifying: ${transfer.name}"
        else -> "Backing up: ${transfer.name}"
    }

    fun currentFileProgress(transfer: BackupTransferItem): Float? =
        if (transfer.state == TransferState.UPLOADING.name && transfer.totalBytes > 0)
            (transfer.transferredBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f)
        else null
}
