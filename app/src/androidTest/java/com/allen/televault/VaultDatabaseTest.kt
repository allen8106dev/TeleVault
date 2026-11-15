package com.allen.televault

import androidx.room.Room
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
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
    /** Create historical databases from checked-in exports; Room itself validates the migrated result.
     * This avoids the migration bundle serializer's incompatible test-runtime default method. */
    private fun createLegacyDatabase(name: String, version: Int): SQLiteDatabase {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val schema = instrumentation.context.assets.open("${VaultDatabase::class.java.canonicalName}/$version.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val path = instrumentation.targetContext.getDatabasePath(name)
        path.parentFile?.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(path, null).apply {
            beginTransaction()
            try {
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    fun sql(raw: String) = raw.replace("\${TABLE_NAME}", entity.getString("tableName"))
                    execSQL(sql(entity.getString("createSql")))
                    val indices = entity.optJSONArray("indices")
                    for (j in 0 until (indices?.length() ?: 0)) execSQL(sql(indices!!.getJSONObject(j).getString("createSql")))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) execSQL(setup.getString(i))
                this.version = version
                setTransactionSuccessful()
            } finally { endTransaction() }
        }
    }
    @After fun close() = database.close()
    @Test fun systemPickerProviderIsProtectedAndReadOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val provider = context.packageManager.resolveContentProvider("${context.packageName}.documents", 0)
        assertNotNull(provider)
        assertTrue(provider!!.exported)
        assertTrue(provider.grantUriPermissions)
        assertEquals("android.permission.MANAGE_DOCUMENTS", provider.readPermission)
        assertEquals("android.permission.MANAGE_DOCUMENTS", provider.writePermission)
    }

    @Test fun pickerCatalogIsScopedSearchablePagedAndExcludesBinnedAndUnverifiedFiles() = runBlocking {
        val photo = CloudFileEntity.from(file)
        val document = photo.copy(key = "7:-100:124", id = "doc", messageId = 124, name = "Notes.pdf", mimeType = "application/pdf", createdAt = 2)
        val hidden = photo.copy(key = "7:-100:125", id = "hidden", messageId = 125)
        dao.upsertFiles(listOf(photo, document, hidden,
            photo.copy(key = "7:-100:126", id = "missing-hash", messageId = 126, sha256 = null),
            photo.copy(key = "8:-100:127", id = "other-account", messageId = 127, accountId = 8),
            photo.copy(key = "7:-200:128", id = "other-chat", messageId = 128, chatId = -200)))
        database.openHelper.writableDatabase.execSQL("""INSERT INTO binned_media
            (id,accountId,chatId,mediaKey,cloudKey,name,mimeType,size,createdAt,isVideo,binnedAt)
            VALUES ('bin',7,-100,'device-alias','7:-100:125','Photo.jpg','image/jpeg',42,1,0,1)""")
        assertEquals(listOf(document.key, photo.key), dao.pickerFiles(7, -100, false, "", 100, 0).map { it.key })
        assertEquals(listOf(photo.key), dao.pickerFiles(7, -100, true, "", 100, 0).map { it.key })
        assertEquals(listOf(document.key), dao.pickerFiles(7, -100, false, "NOTES", 100, 0).map { it.key })
        assertEquals(listOf(photo.key), dao.pickerFiles(7, -100, false, "", 1, 1).map { it.key })
        assertTrue(dao.pickerFiles(7, -100, false, "", 10, 2).isEmpty())
    }
    @Test fun peopleUploadDiscoveryUsesOnlyCompletedMatchingScopedEvidence() = runBlocking {
        val cloud = CloudFileEntity.from(file)
        dao.upsertFiles(listOf(cloud))
        val valid = TransferEntity("valid", 7, -100, "UPLOAD", "COMPLETED", "Photo.jpg", "content://media/1",
            totalBytes = file.size, cloudKey = cloud.key, sha256 = file.sha256)
        dao.upsertTransfer(valid)
        dao.upsertTransfer(valid.copy(id = "queued", state = "QUEUED"))
        dao.upsertTransfer(valid.copy(id = "wrong-bytes", totalBytes = file.size + 1))
        dao.upsertTransfer(valid.copy(id = "wrong-hash", sha256 = "cd".repeat(32)))
        dao.upsertTransfer(valid.copy(id = "other-account", accountId = 8))
        dao.upsertTransfer(valid.copy(id = "other-chat", chatId = -200))
        dao.upsertTransfer(valid.copy(id = "download", direction = "DOWNLOAD"))
        assertEquals(listOf("valid"), dao.completedPeopleUploads(7, -100).map { it.transfer.id })
        assertTrue(dao.completedPeopleUploads(8, -100).isEmpty())
        assertTrue(dao.completedPeopleUploads(7, -200).isEmpty())
        Unit
    }
    @Test fun peopleIndexIsScopedAndFailedPhotoCommitPreservesTheExistingIndex() = runBlocking {
        fun person(id: String, account: Long, chat: Long) = PersonEntity(id,account,chat)
        fun face(id: String, person: PersonEntity) = FaceSampleEntity(id,person.accountId,person.chatId,person.id,"content://media/1",byteArrayOf(1),0f,0f,40f,40f)
        val a=person("a",7,-100); val b=person("b",7,-200); val c=person("c",8,-100)
        for (person in listOf(a,b,c)) dao.commitFaceScan(FaceScanEntity(person.accountId,person.chatId,"content://media/1","v1"),listOf(person),listOf(face(person.id,person)))
        assertEquals(listOf("a"),dao.observePeople(7,-100).first().map { it.id })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { dao.commitFaceScan(FaceScanEntity(7,-100,"content://media/1","v2"),listOf(b),listOf(face("bad",b))) } }
        assertEquals("v1",dao.faceScans(7,-100).single().signature)
        assertEquals("a",dao.observeFaces(7,-100).first().single().id)
        dao.forgetPeople(7,-100)
        assertTrue(dao.observeFaces(7,-100).first().isEmpty())
        assertEquals("b",dao.observeFaces(7,-200).first().single().id)
        assertEquals("c",dao.observeFaces(8,-100).first().single().id)
    }
    @Test fun peopleMigrationPreservesFilesAndAddsAnEmptyIndex() = runBlocking {
        val name="people-migration-${UUID.randomUUID()}"
        createLegacyDatabase(name,8).apply {
            execSQL("INSERT INTO cloud_files (`key`,id,accountId,chatId,messageId,telegramFileId,name,mimeType,size,createdAt,uploadedAt,sha256,folder,indexGeneration) VALUES ('7:-100:123','old',7,-100,123,1,'old.jpg','image/jpeg',42,100,200,NULL,'','old')")
            close()
        }
        val migrated=Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,VaultDatabase::class.java,name).addMigrations(VaultDatabase.MIGRATION_8_9).build()
        try {
            assertEquals("old",migrated.dao().observeFiles(7,-100).first().single().id)
            assertTrue(migrated.dao().observePeople(7,-100).first().isEmpty())
            assertTrue(migrated.dao().observeFaces(7,-100).first().isEmpty())
        } finally { migrated.close(); InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name) }
    }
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
    @Test fun expiredCooldownCleanupCannotDeleteANewerFloodWaitValue() = runBlocking {
        dao.metadata(AppMetadataEntity("cooldown_7", "expired-value"))
        dao.metadata(AppMetadataEntity("cooldown_7", "new-active-value"))

        assertEquals(0, dao.deleteMetadataIfUnchanged("cooldown_7", "expired-value"))
        assertEquals("new-active-value", dao.metadata("cooldown_7")?.value)
    }
    @Test fun refreshingOneCloudMessageUpdatesItsRowWithoutDuplicatesOrLosingBackupHistory() = runBlocking {
        val original = CloudFileEntity.from(file).copy(localPath = "/cache/verified", indexGeneration = "old")
        dao.upsertFiles(listOf(original))
        dao.backup(BackupRecordEntity("history", 7, -100, file.sha256!!, original.key, 99))
        dao.upsertFiles(listOf(original.copy(telegramFileId = 42, indexGeneration = "refresh")))
        assertEquals(1, dao.observeFiles(7, -100).first().size)
        assertEquals(42, dao.file(original.key)?.telegramFileId)
        assertEquals("/cache/verified", dao.file(original.key)?.localPath)
        assertEquals(99L, dao.backupRecord(7, -100, file.sha256!!)?.verifiedAt)
    }
    @Test fun folderMoveChangesOnlyAssociationAndPreservesTelegramReferences() = runBlocking {
        val original = CloudFileEntity.from(file)
        dao.upsertFiles(listOf(original))
        val now = System.currentTimeMillis()
        val folder = ManagedFolderEntity("folder-a", 7, -100, null, "Trips", "trips", now, now)
        dao.insertFolder(folder)
        dao.assignFolder(original.key, folder.id, "Trips")
        val moved = dao.file(original.key)!!
        assertEquals(original.id, moved.id)
        assertEquals(original.messageId, moved.messageId)
        assertEquals(original.telegramFileId, moved.telegramFileId)
        assertEquals(original.sha256, moved.sha256)
        assertEquals(original.localPath, moved.localPath)
        assertEquals(folder.id, moved.folderId)
        assertEquals("Trips", moved.folder)
    }

    @Test fun foldersAreScopedAndNestedUnderStableIds() = runBlocking {
        val now = System.currentTimeMillis()
        dao.insertFolder(ManagedFolderEntity("root", 7, -100, null, "Trips", "trips", now, now))
        dao.insertFolder(ManagedFolderEntity("nested", 7, -100, "root", "2026", "2026", now, now))
        assertEquals("nested", dao.childFolders(7, -100, "root").single().id)
        assertTrue(dao.childFolders(8, -100, "root").isEmpty())
        assertTrue(dao.childFolders(7, -200, null).isEmpty())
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
    @Test fun pickedUriAndCloudDownloadLookupsAreScopedAndIgnoreCancelledRows() = runBlocking {
        val uri = "content://provider/document/1"
        dao.upsertTransfer(TransferEntity("upload", 7, -100, "UPLOAD", name = "report.pdf", sourceUri = uri))
        dao.upsertTransfer(TransferEntity("cancelled", 7, -100, "UPLOAD", "CANCELLED", "report.pdf", uri))
        dao.upsertTransfer(TransferEntity("download", 7, -100, "DOWNLOAD", name = "report.pdf", cloudKey = "7:-100:123"))
        assertEquals("upload", dao.transferForSource(7, -100, uri)?.id)
        assertNull(dao.transferForSource(8, -100, uri))
        assertNull(dao.transferForSource(7, -200, uri))
        assertEquals("download", dao.downloadForFile(7, -100, "7:-100:123")?.id)
        assertNull(dao.downloadForFile(8, -100, "7:-100:123"))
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
    @Test fun generationUpgradePreservesLegacyCompletionAndQueuesOnlyLaterChanges() = runBlocking {
        val uri = "content://media/images/legacy"
        val legacy = BackupCandidateEntity("legacy-id", 7, -100, uri, 42, 100)
        val completed = TransferEntity("legacy-id", 7, -100, "UPLOAD", "VERIFYING", "Photo.jpg", uri,
            "image/jpeg", 42, 42, originalCreatedAt = 90)
        dao.discover(legacy, completed)
        dao.confirm(file.copy(id = "legacy-id"), "legacy-id")

        val firstGenerationId = "generation-101"
        val firstGeneration = BackupCandidateEntity(firstGenerationId, 7, -100, uri, 42, 100, 101)
        val firstTransfer = TransferEntity(firstGenerationId, 7, -100, "UPLOAD", name = "Photo.jpg", sourceUri = uri,
            mimeType = "image/jpeg", totalBytes = 42, originalCreatedAt = 90)
        assertFalse(dao.discover(firstGeneration, firstTransfer))
        assertEquals("COMPLETED", dao.transfer("legacy-id")?.state)
        assertEquals(101L, dao.candidate("legacy-id")?.generationModified)

        val changedId = "generation-102"
        assertTrue(dao.discover(firstGeneration.copy(id = changedId, generationModified = 102), firstTransfer.copy(id = changedId)))
        assertEquals("COMPLETED", dao.transfer("legacy-id")?.state)
        assertEquals("QUEUED", dao.transfer(changedId)?.state)
        assertEquals(1, dao.observeBackupCounts(7, -100).first().completed)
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
        createLegacyDatabase(name, 2).apply {
            execSQL("""INSERT INTO cloud_files (`key`, id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath, indexGeneration) VALUES ('7:-100:123', 'legacy-id', 7, -100, 123, 9, 'legacy.jpg', 'image/jpeg', 42, 100, 200, NULL, '', NULL, 'old')""")
            close()
        }
        val migrated = Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, VaultDatabase::class.java, name)
            .addMigrations(VaultDatabase.MIGRATION_2_3, VaultDatabase.MIGRATION_3_4, VaultDatabase.MIGRATION_4_5, VaultDatabase.MIGRATION_5_6, VaultDatabase.MIGRATION_6_7, VaultDatabase.MIGRATION_7_8, VaultDatabase.MIGRATION_8_9).build()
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

    @Test fun generationCheckpointMigrationPreservesCandidatesTransfersAndCloudConfirmations() = runBlocking {
        val name = "vault-generation-migration-${UUID.randomUUID()}"
        createLegacyDatabase(name, 3).apply {
            execSQL("INSERT INTO backup_candidates (id, accountId, chatId, sourceUri, size, modifiedAt) VALUES ('legacy-candidate', 7, -100, 'content://media/images/1', 42, 100)")
            execSQL("INSERT INTO transfers (id, accountId, chatId, direction, state, name, sourceUri, mimeType, totalBytes, transferredBytes, cloudKey, createdAt, originalCreatedAt) VALUES ('legacy-candidate', 7, -100, 'UPLOAD', 'COMPLETED', 'Photo.jpg', 'content://media/images/1', 'image/jpeg', 42, 42, '7:-100:123', 101, 100)")
            execSQL("INSERT INTO cloud_files (`key`, id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, indexGeneration) VALUES ('7:-100:123', 'legacy-id', 7, -100, 123, 9, 'Photo.jpg', 'image/jpeg', 42, 100, 200, '${"ab".repeat(32)}', '', 'old')")
            execSQL("INSERT INTO backup_records (id, accountId, chatId, sha256, cloudKey, verifiedAt) VALUES ('7:-100:123', 7, -100, '${"ab".repeat(32)}', '7:-100:123', 200)")
            close()
        }
        val migrated = Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, VaultDatabase::class.java, name)
            .addMigrations(VaultDatabase.MIGRATION_1_2, VaultDatabase.MIGRATION_2_3, VaultDatabase.MIGRATION_3_4, VaultDatabase.MIGRATION_4_5, VaultDatabase.MIGRATION_5_6, VaultDatabase.MIGRATION_6_7, VaultDatabase.MIGRATION_7_8, VaultDatabase.MIGRATION_8_9).build()
        try {
            assertEquals("COMPLETED", migrated.dao().transfer("legacy-candidate")?.state)
            assertEquals(0L, migrated.dao().candidate("legacy-candidate")?.generationModified)
            assertEquals("legacy-id", migrated.dao().observeFiles(7, -100).first().single().id)
            val records = migrated.openHelper.readableDatabase.query("SELECT count(*) FROM backup_records")
            records.use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
            val index = migrated.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_backup_candidates_accountId_chatId_sourceUri'")
            index.use { assertTrue(it.moveToFirst()) }
        } finally {
            migrated.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)
        }
    }

    @Test fun binMigrationPreservesAlbumsAndDoesNotExpireEntries() = runBlocking {
        val name = "vault-bin-migration-${UUID.randomUUID()}"
        createLegacyDatabase(name, 7).apply {
            execSQL("INSERT INTO albums (id, accountId, name, createdAt, coverMediaKey) VALUES ('album-1', 7, 'Trip', 100, 'media-1')")
            execSQL("INSERT INTO album_items (id, albumId, mediaKey, deviceUri, cloudKey, addedAt) VALUES ('item-1', 'album-1', 'media-1', 'content://media/1', '7:-100:123', 100)")
            execSQL("""INSERT INTO cloud_files (`key`, id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath, indexGeneration) VALUES ('7:-100:123', 'file-1', 7, -100, 123, 9, 'Photo.jpg', 'image/jpeg', 42, 100, 200, NULL, '', NULL, 'old')""")
            close()
        }
        val migrated = Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, VaultDatabase::class.java, name)
            .addMigrations(VaultDatabase.MIGRATION_7_8, VaultDatabase.MIGRATION_8_9).build()
        try {
            assertEquals("Trip", migrated.dao().album(7, "album-1")?.name)
            assertEquals(1, migrated.dao().albumItems("album-1").size)
            assertEquals("file-1", migrated.dao().observeFiles(7, -100).first().single().id)
            assertTrue(migrated.dao().binnedMedia(7).isEmpty())
            migrated.dao().insertBinnedMedia(listOf(BinnedMediaEntity("bin-1", 7, -100, "media-1", "content://media/1", "7:-100:123", "Photo.jpg", "image/jpeg", 42, 100, false, 200)))
            assertEquals(1, migrated.dao().binnedMedia(7).size)
            migrated.dao().pruneGeneration(7, -100, "new")
            assertEquals(1, migrated.dao().binnedMedia(7).size)
        } finally {
            migrated.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)
        }
    }
}
