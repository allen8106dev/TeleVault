package com.allen.televault

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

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
    @Test fun rediscoveryNeverResetsCompletedTransfer() = runBlocking {
        val candidate = BackupCandidateEntity("backup", 7, -100, "content://media/1", 42, 100)
        val transfer = TransferEntity("backup", 7, -100, "UPLOAD", name = "Photo.jpg")
        dao.discover(candidate, transfer)
        dao.state("backup", "VERIFYING")
        dao.confirm(file, "backup")
        dao.discover(candidate, transfer)
        assertEquals("COMPLETED", dao.transfer("backup")?.state)
        val counts = dao.observeBackupCounts(7, -100).first()
        assertEquals(1, counts.eligible); assertEquals(1, counts.completed)
        assertEquals(0, dao.observeBackupCounts(8, -100).first().eligible)
    }
    @Test fun candidatesAndTransfersAreCommittedTogetherAndScoped() = runBlocking {
        dao.discover(BackupCandidateEntity("one", 7, -100, "content://media/1", 42, 100),
            TransferEntity("one", 7, -100, "UPLOAD", name = "Photo.jpg"))
        assertEquals("one", dao.backupPending(7, -100).single().id)
        assertTrue(dao.backupPending(7, -200).isEmpty())
        assertTrue(dao.backupPending(8, -100).isEmpty())
        assertTrue(dao.orphanCandidates(7).isEmpty())
        assertEquals(1, dao.observeBackupCounts(7, -100).first().pending)
    }
    @Test fun failureAndCancellationRemainVisibleInBackupCounts() = runBlocking {
        for ((id, state) in listOf("failed" to "FAILED", "cancelled" to "CANCELLED")) {
            dao.discover(BackupCandidateEntity(id, 7, -100, "content://media/$id", 42, 100),
                TransferEntity(id, 7, -100, "UPLOAD", state, "Photo.jpg"))
        }
        assertEquals(2, dao.observeBackupCounts(7, -100).first().failed)
        assertEquals(0, dao.observeBackupCounts(7, -100).first().completed)
        assertEquals("failed", dao.backupPending(7, -100).single().id)
    }

    @Test fun galleryIndexMigrationPreservesExistingCloudRecords() = runBlocking {
        val name = "vault-migration-${UUID.randomUUID()}"
        val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), VaultDatabase::class.java)
        helper.createDatabase(name, 2).apply {
            execSQL("""INSERT INTO cloud_files (`key`, id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath, indexGeneration) VALUES ('7:-100:123', 'legacy-id', 7, -100, 123, 9, 'legacy.jpg', 'image/jpeg', 42, 100, 200, NULL, '', NULL, 'old')""")
            close()
        }
        val migrated = Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, VaultDatabase::class.java, name)
            .addMigrations(VaultDatabase.MIGRATION_2_3).build()
        try {
            val record = migrated.dao().observeFiles(7, -100).first().single()
            assertEquals("legacy-id", record.id)
            val index = migrated.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_cloud_files_accountId_chatId_createdAt'")
            index.use { assertTrue(it.moveToFirst()) }
        } finally {
            migrated.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)
        }
    }
}
