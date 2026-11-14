package com.allen.televault.feature.backup

import com.allen.televault.domain.model.TransferRules
import com.allen.televault.domain.model.TransferState

internal enum class TransferFilter(val label: String) {
    ALL("All"), ACTIVE("In progress"), ATTENTION("Needs attention"), COMPLETED("Completed");

    fun accepts(state: String): Boolean = when (this) {
        ALL -> true
        ACTIVE -> TransferState.entries.firstOrNull { it.name == state }?.let { it !in TransferRules.terminal } == true
        ATTENTION -> state == "FAILED" || state == "CANCELLED"
        COMPLETED -> state == "COMPLETED"
    }

    companion object {
        fun forStorage(transfers: List<BackupTransferItem>, account: Long, chat: Long?): List<BackupTransferItem> =
            if (account == 0L || chat == null) emptyList()
            else transfers.filter { it.accountId == account && it.chatId == chat }
    }
}
