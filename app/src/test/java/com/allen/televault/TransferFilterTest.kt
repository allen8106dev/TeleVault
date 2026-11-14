package com.allen.televault

import com.allen.televault.feature.backup.BackupTransferItem
import com.allen.televault.feature.backup.TransferFilter
import com.allen.televault.domain.model.TransferState
import org.junit.Assert.*
import org.junit.Test

class TransferFilterTest {
    private fun transfer(account: Long, chat: Long) = BackupTransferItem(
        "$account:$chat", account, chat, "UPLOAD", "QUEUED", "photo.jpg", "content://media/1", "image/jpeg",
        100, 0, null, null, null, 1, null, 1)

    @Test fun historyIsScopedToBothAccountAndDestination() {
        val expected = transfer(7, -100)
        val all = listOf(expected, transfer(7, -200), transfer(8, -100))
        assertEquals(listOf(expected), TransferFilter.forStorage(all, 7, -100))
        assertTrue(TransferFilter.forStorage(all, 0, -100).isEmpty())
        assertTrue(TransferFilter.forStorage(all, 7, null).isEmpty())
    }

    @Test fun onlyVerifiedCompletionBelongsInCompletedFilter() {
        TransferState.entries.forEach { state ->
            assertEquals(state == TransferState.COMPLETED, TransferFilter.COMPLETED.accepts(state.name))
            assertEquals(state == TransferState.FAILED || state == TransferState.CANCELLED, TransferFilter.ATTENTION.accepts(state.name))
        }
        assertFalse(TransferFilter.ACTIVE.accepts("UNKNOWN"))
        assertTrue(TransferFilter.ACTIVE.accepts("VERIFYING"))
        assertTrue(TransferFilter.ACTIVE.accepts("QUEUED"))
        assertFalse(TransferFilter.ACTIVE.accepts("COMPLETED"))
    }
}
