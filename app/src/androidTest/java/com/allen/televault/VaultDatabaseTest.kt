package com.allen.televault

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class VaultDatabaseTest {
    private val database = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, VaultDatabase::class.java).build()
    private val dao = database.dao()
    private val file = CloudFile("file-id", 7, -100, 123, 1, "Photo.jpg", "image/jpeg", 42, 1, 2, "ab".repeat(32))
    @After fun close() = database.close()
    @Test fun confirmedUploadPersistsFileAndTransferTogether() = runBlocking {
        dao.upsertTransfer(TransferEntity("operation", 7, -100, "UPLOAD", "VERIFYING", "Photo.jpg"))
        dao.confirm(file, "operation")
        assertEquals("COMPLETED", dao.transfer("operation")?.state)
        assertEquals(file.id, dao.observeFiles(7, -100).first().single().id)
    }
    @Test fun duplicateLookupIsScopedToAccountAndDestination() = runBlocking {
        dao.upsertFiles(listOf(CloudFileEntity.from(file)))
        assertNotNull(dao.duplicate(7, -100, file.sha256!!))
        assertNull(dao.duplicate(8, -100, file.sha256))
        assertNull(dao.duplicate(7, -200, file.sha256))
    }
    @Test fun recoveryPruningCannotDeleteOtherAccounts() = runBlocking {
        dao.upsertFiles(listOf(CloudFileEntity.from(file).copy(indexGeneration = "old"), CloudFileEntity.from(file.copy(accountId = 8)).copy(indexGeneration = "old")))
        dao.pruneGeneration(7, -100, "new")
        assertTrue(dao.observeFiles(7, -100).first().isEmpty())
        assertEquals(1, dao.observeFiles(8, -100).first().size)
    }
    @Test fun queuedTransfersRemainInDatabaseUntilProcessed() = runBlocking {
        dao.upsertTransfer(TransferEntity("queue", 7, -100, "UPLOAD", name = "Backup.jpg"))
        assertEquals("QUEUED", dao.activeTransfers(7).single().state)
        assertTrue(dao.activeTransfers(8).isEmpty())
    }
    @Test fun cancellationWinsAgainstLateStateTransition() = runBlocking {
        dao.upsertTransfer(TransferEntity("cancel-race", 7, -100, "UPLOAD", "CANCELLED", "Photo.jpg"))
        assertEquals(0, dao.transition("cancel-race", "UPLOADING", "VERIFYING"))
        try { dao.confirm(file, "cancel-race"); fail("Late confirmation should require explicit reconciliation") } catch (_: IllegalStateException) { }
        assertEquals("CANCELLED", dao.transfer("cancel-race")?.state)
        assertTrue(dao.observeFiles(7, -100).first().isEmpty())
    }
}
