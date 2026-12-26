package com.allen.televault.data.local

import androidx.room.*
import com.allen.televault.domain.model.*
import kotlinx.coroutines.flow.Flow
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "backup_candidates", indices = [Index(value = ["accountId", "chatId"]), Index(value = ["accountId", "chatId", "sourceUri"])])
data class BackupCandidateEntity(@PrimaryKey val id: String, val accountId: Long, val chatId: Long,
    val sourceUri: String, val size: Long, val modifiedAt: Long, val generationModified: Long = 0)

data class BackupCounts(val eligible: Int = 0, val completed: Int = 0, val pending: Int = 0,
    val uploading: Int = 0, val failed: Int = 0, val lastSuccess: Long? = null)

data class GalleryTransferRecord(
    @Embedded val transfer: TransferEntity,
    @ColumnInfo(name = "candidateSize") val candidateSize: Long?,
    @ColumnInfo(name = "candidateModifiedAt") val candidateModifiedAt: Long?,
    @ColumnInfo(name = "candidateGeneration") val candidateGeneration: Long?,
)

@Entity(tableName = "cloud_files", indices = [Index(value = ["accountId", "chatId", "messageId"], unique = true), Index(value = ["accountId", "chatId", "sha256"]), Index(value = ["accountId", "chatId", "createdAt"]), Index("createdAt")])
data class CloudFileEntity(
    @PrimaryKey val key: String,
    val id: String, val accountId: Long, val chatId: Long, val messageId: Long,
    val telegramFileId: Int, val name: String, val mimeType: String, val size: Long,
    val createdAt: Long, val uploadedAt: Long, val sha256: String?, val folder: String = "",
    val localPath: String? = null, val indexGeneration: String = "", val folderId: String? = null,
) {
    fun model() = CloudFile(id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath, folderId)
    companion object { fun from(file: CloudFile) = with(file) {
        CloudFileEntity("$accountId:$chatId:$messageId", id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath, folderId = folderId)
    } }
}

@Entity(tableName = "folders", indices = [Index(value = ["accountId", "path"], unique = true)])
data class FolderEntity(@PrimaryKey val id: String, val accountId: Long, val path: String)

@Entity(tableName = "managed_folders", indices = [Index(value = ["accountId", "chatId", "parentId", "normalizedName"], unique = true), Index(value = ["accountId", "chatId", "parentId"])])
data class ManagedFolderEntity(
    @PrimaryKey val id: String, val accountId: Long, val chatId: Long, val parentId: String?,
    val name: String, val normalizedName: String, val createdAt: Long, val modifiedAt: Long,
)

@Entity(tableName = "transfers", indices = [Index("accountId"), Index("state"), Index(value = ["accountId", "chatId", "sourceUri"])])
data class TransferEntity(
    @PrimaryKey val id: String, val accountId: Long, val chatId: Long,
    val direction: String, val state: String = TransferState.QUEUED.name,
    val name: String, val sourceUri: String = "", val mimeType: String = "application/octet-stream",
    val totalBytes: Long = 0, val transferredBytes: Long = 0,
    val cloudKey: String? = null, val stagedPath: String? = null, val sha256: String? = null,
    val pendingMessageId: Long? = null, val createdAt: Long = System.currentTimeMillis(),
    val error: String? = null, val originalCreatedAt: Long = createdAt,
)

@Entity(tableName = "backup_records", indices = [Index(value = ["accountId", "chatId", "sha256"], unique = true)])
data class BackupRecordEntity(@PrimaryKey val id: String, val accountId: Long, val chatId: Long, val sha256: String, val cloudKey: String, val verifiedAt: Long)

@Entity(tableName = "app_metadata")
data class AppMetadataEntity(@PrimaryKey val key: String, val value: String)

@Entity(tableName = "albums", indices = [Index("accountId"), Index(value = ["accountId", "name"])])
data class AlbumEntity(
    @PrimaryKey val id: String,
    val accountId: Long,
    val name: String,
    val createdAt: Long,
    val coverMediaKey: String? = null,
)

@Entity(
    tableName = "album_items",
    indices = [
        Index("albumId"),
        Index(value = ["albumId", "mediaKey"], unique = true),
        Index("mediaKey"),
    ]
)
data class AlbumItemEntity(
    @PrimaryKey val id: String,
    val albumId: String,
    val mediaKey: String,
    val deviceUri: String? = null,
    val cloudKey: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
)

data class AlbumWithCount(
    @Embedded val album: AlbumEntity,
    @ColumnInfo(name = "itemCount") val itemCount: Int,
)

@Entity(
    tableName = "binned_media",
    indices = [
        Index("accountId"),
        Index(value = ["accountId", "mediaKey"], unique = true),
        Index("cloudKey"),
        Index("deviceUri"),
    ]
)
data class BinnedMediaEntity(
    @PrimaryKey val id: String,
    val accountId: Long,
    val chatId: Long,
    val mediaKey: String,
    val deviceUri: String? = null,
    val cloudKey: String? = null,
    val name: String,
    val mimeType: String,
    val size: Long,
    val createdAt: Long,
    val isVideo: Boolean,
    val binnedAt: Long = System.currentTimeMillis(),
)

@Dao
interface VaultDao {
    @Query("SELECT * FROM people WHERE accountId = :account AND chatId = :chat ORDER BY id")
    suspend fun libraryPeople(account: Long, chat: Long): List<PersonEntity>
    @Query("SELECT * FROM face_samples WHERE accountId = :account AND chatId = :chat ORDER BY id")
    suspend fun libraryFaces(account: Long, chat: Long): List<FaceSampleEntity>
    @Query("SELECT * FROM managed_folders WHERE accountId = :account AND chatId = :chat ORDER BY id")
    suspend fun libraryFolders(account: Long, chat: Long): List<ManagedFolderEntity>
    @Transaction suspend fun queueCopy(transfer: TransferEntity, marker: AppMetadataEntity?) {
        upsertTransfer(transfer)
        if (marker != null) metadata(marker)
    }
    @Query("SELECT * FROM albums WHERE accountId = :account ORDER BY id")
    suspend fun libraryAlbums(account: Long): List<AlbumEntity>
    @Query("SELECT * FROM cloud_files WHERE accountId = :account AND chatId = :chat AND mimeType = 'application/vnd.televault.library' ORDER BY messageId DESC")
    fun libraryCopies(account: Long, chat: Long): Flow<List<CloudFileEntity>>
    @Query("SELECT `key` FROM app_metadata WHERE substr(`key`, 1, length(:prefix)) = :prefix ORDER BY `key`")
    suspend fun libraryDecisions(prefix: String): List<String>
    @Query("SELECT value FROM app_metadata WHERE substr(`key`, 1, length(:prefix)) = :prefix ORDER BY `key`")
    suspend fun libraryStars(prefix: String): List<String>

    // Picker reads are scoped and exclude the Bin in SQL, including device/cloud aliases.
    @Query("""SELECT * FROM cloud_files AS f WHERE f.accountId = :account AND f.chatId = :chat
        AND f.messageId > 0 AND f.size >= 0 AND LENGTH(f.sha256) = 64
        AND (:photos = 0 OR f.mimeType LIKE 'image/%' OR f.mimeType LIKE 'video/%')
        AND (:query = '' OR INSTR(LOWER(f.name), LOWER(:query)) > 0)
        AND NOT EXISTS (SELECT 1 FROM binned_media AS b WHERE b.accountId = :account AND b.chatId = :chat
            AND (b.cloudKey = f.`key` OR b.mediaKey = f.`key` OR b.mediaKey = 'cloud:' || f.`key`))
        ORDER BY f.createdAt DESC, f.messageId DESC LIMIT :limit OFFSET :offset""")
    suspend fun pickerFiles(account: Long, chat: Long, photos: Boolean, query: String, limit: Int, offset: Int): List<CloudFileEntity>

    @Query("SELECT * FROM people WHERE accountId = :account AND chatId = :chat ORDER BY name, id")
    fun observePeople(account: Long, chat: Long): Flow<List<PersonEntity>>
    @Query("SELECT * FROM face_samples WHERE accountId = :account AND chatId = :chat")
    fun observeFaces(account: Long, chat: Long): Flow<List<FaceSampleEntity>>
    @Query("SELECT id, personId FROM face_samples WHERE accountId = :account AND chatId = :chat")
    fun observePeopleMembership(account: Long, chat: Long): Flow<List<PeopleMembership>>
    @Query("SELECT * FROM face_scans WHERE accountId = :account AND chatId = :chat")
    suspend fun faceScans(account: Long, chat: Long): List<FaceScanEntity>
    @Query("SELECT * FROM face_scans WHERE accountId = :account AND chatId = :chat AND mediaKey = :mediaKey")
    suspend fun faceScan(account: Long, chat: Long, mediaKey: String): FaceScanEntity?
    @Query("SELECT * FROM face_scans WHERE accountId = :account AND chatId = :chat AND signature = :signature LIMIT 1")
    suspend fun faceScanWithSignature(account: Long, chat: Long, signature: String): FaceScanEntity?
    @Query("SELECT * FROM face_samples WHERE accountId = :account AND chatId = :chat AND id = :id")
    suspend fun faceSample(account: Long, chat: Long, id: String): FaceSampleEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertPeople(people: List<PersonEntity>)
    @Insert suspend fun insertFaces(faces: List<FaceSampleEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertFaceScan(scan: FaceScanEntity)
    @Query("DELETE FROM face_samples WHERE accountId = :account AND chatId = :chat AND mediaKey = :mediaKey")
    suspend fun deletePhotoFaces(account: Long, chat: Long, mediaKey: String)
    @Query("DELETE FROM people WHERE accountId = :account AND chatId = :chat AND NOT EXISTS (SELECT 1 FROM face_samples WHERE face_samples.personId = people.id AND face_samples.accountId = :account AND face_samples.chatId = :chat)")
    suspend fun deleteEmptyPeople(account: Long, chat: Long)
    @Query("DELETE FROM face_scans WHERE accountId = :account AND chatId = :chat AND mediaKey = :mediaKey")
    suspend fun deleteFaceScan(account: Long, chat: Long, mediaKey: String)
    @Transaction suspend fun commitFaceScan(scan: FaceScanEntity, people: List<PersonEntity>, faces: List<FaceSampleEntity>, deviceAlias: String? = null) {
        require(people.all { it.accountId == scan.accountId && it.chatId == scan.chatId })
        require(faces.all { it.accountId == scan.accountId && it.chatId == scan.chatId && it.mediaKey == scan.mediaKey && people.any { person -> person.id == it.personId } })
        deletePhotoFaces(scan.accountId, scan.chatId, scan.mediaKey)
        insertPeople(people); insertFaces(faces); insertFaceScan(scan)
        if (deviceAlias != null && deviceAlias != scan.mediaKey) {
            require(deviceAlias.startsWith("content://"))
            deletePhotoFaces(scan.accountId, scan.chatId, deviceAlias)
            deleteFaceScan(scan.accountId, scan.chatId, deviceAlias)
        }
        deleteEmptyPeople(scan.accountId, scan.chatId)
    }
    @Query("UPDATE people SET name = :name WHERE accountId = :account AND chatId = :chat AND id = :id")
    suspend fun namePerson(account: Long, chat: Long, id: String, name: String)
    @Query("UPDATE face_samples SET personId = :target WHERE accountId = :account AND chatId = :chat AND personId = :source")
    suspend fun reassignPerson(account: Long, chat: Long, source: String, target: String)
    @Query("UPDATE face_samples SET personId = :person WHERE accountId = :account AND chatId = :chat AND id = :face")
    suspend fun reassignFace(account: Long, chat: Long, face: String, person: String)
    @Query("DELETE FROM face_samples WHERE accountId = :account AND chatId = :chat") suspend fun clearFaces(account: Long, chat: Long)
    @Query("DELETE FROM face_scans WHERE accountId = :account AND chatId = :chat") suspend fun clearFaceScans(account: Long, chat: Long)
    @Query("DELETE FROM people WHERE accountId = :account AND chatId = :chat") suspend fun clearPeople(account: Long, chat: Long)
    @Transaction suspend fun forgetPeople(account: Long, chat: Long) { clearFaces(account, chat); clearFaceScans(account, chat); clearPeople(account, chat) }
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertCandidate(candidate: BackupCandidateEntity): Long
    @Query("SELECT * FROM backup_candidates WHERE id = :id") suspend fun candidate(id: String): BackupCandidateEntity?
    @Query("SELECT * FROM backup_candidates WHERE accountId = :account AND chatId = :chat AND sourceUri = :uri ORDER BY generationModified DESC LIMIT 1")
    suspend fun latestCandidateForUri(account: Long, chat: Long, uri: String): BackupCandidateEntity?
    @Query("UPDATE backup_candidates SET generationModified = :generation WHERE id = :id")
    suspend fun updateCandidateGeneration(id: String, generation: Long)
    @Transaction suspend fun discover(candidate: BackupCandidateEntity, transfer: TransferEntity): Boolean {
        val previous = latestCandidateForUri(candidate.accountId, candidate.chatId, candidate.sourceUri)
        if (previous != null) {
            val previousTransfer = transfer(previous.id)
            val sameMetadata = previous.size == candidate.size && previous.modifiedAt == candidate.modifiedAt &&
                previous.sourceUri == transfer.sourceUri && previousTransfer != null && previousTransfer.name == transfer.name &&
                previousTransfer.mimeType == transfer.mimeType && previousTransfer.originalCreatedAt == transfer.originalCreatedAt
            if (sameMetadata && previous.generationModified == candidate.generationModified) return false
            // Upgrade legacy candidates without creating a duplicate queue item on the first full scan.
            if (sameMetadata && previous.generationModified == 0L && candidate.generationModified > 0L) {
                updateCandidateGeneration(previous.id, candidate.generationModified)
                return false
            }
        }
        if (insertCandidate(candidate) == -1L) return false
        upsertTransfer(transfer)
        return true
    }
    @Query("SELECT t.* FROM transfers t INNER JOIN backup_candidates b ON b.id = t.id WHERE b.accountId = :account AND b.chatId = :chat AND t.state != 'COMPLETED' AND t.state != 'CANCELLED' ORDER BY CASE WHEN t.state = 'FAILED' THEN 1 ELSE 0 END, t.createdAt LIMIT 100")
    suspend fun backupPending(account: Long, chat: Long): List<TransferEntity>
    @Query("SELECT t.* FROM transfers t INNER JOIN backup_candidates b ON b.id = t.id WHERE b.accountId = :account AND b.chatId = :chat AND t.state = 'FAILED' AND t.pendingMessageId IS NOT NULL ORDER BY t.createdAt DESC LIMIT 50")
    fun observeAmbiguousBackupTransfers(account: Long, chat: Long): Flow<List<TransferEntity>>
    @Query("SELECT t.* FROM transfers t LEFT JOIN backup_candidates b ON b.id = t.id WHERE t.accountId = :account AND b.id IS NULL AND t.state = 'QUEUED'")
    suspend fun orphanCandidates(account: Long): List<TransferEntity>
    @Query("SELECT * FROM backup_candidates WHERE accountId = :account AND chatId = :chat")
    fun observeCandidates(account: Long, chat: Long): Flow<List<BackupCandidateEntity>>
    @Query("SELECT COUNT(*) AS eligible, COALESCE(SUM(t.state = 'COMPLETED'), 0) AS completed, COALESCE(SUM(t.state = 'QUEUED'), 0) AS pending, COALESCE(SUM(t.state IN ('PREPARING','UPLOADING','VERIFYING')), 0) AS uploading, COALESCE(SUM(t.state IN ('FAILED','CANCELLED')), 0) AS failed, MAX(CASE WHEN t.state = 'COMPLETED' THEN r.verifiedAt END) AS lastSuccess FROM backup_candidates b INNER JOIN transfers t ON t.id = b.id LEFT JOIN backup_records r ON r.cloudKey = t.cloudKey WHERE b.accountId = :account AND b.chatId = :chat")
    fun observeBackupCounts(account: Long, chat: Long): Flow<BackupCounts>
    @Query("SELECT COUNT(*) AS fileCount, COALESCE(SUM(size), 0) AS totalBytes FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId")
    fun observeStorageStats(accountId: Long, chatId: Long): Flow<CloudStorageStats>
    @Query("SELECT * FROM app_metadata WHERE `key` = :key") fun observeMetadata(key: String): Flow<AppMetadataEntity?>
    @Query("SELECT * FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId ORDER BY createdAt DESC")
    fun observeFiles(accountId: Long, chatId: Long): Flow<List<CloudFileEntity>>
    @Query("SELECT * FROM cloud_files WHERE accountId = :account AND chatId = :chat AND folderId = :folder ORDER BY createdAt DESC")
    suspend fun filesInFolder(account: Long, chat: Long, folder: String): List<CloudFileEntity>
    @Query("SELECT * FROM cloud_files WHERE accountId = :account AND chatId = :chat")
    suspend fun allFiles(account: Long, chat: Long): List<CloudFileEntity>
    @Query("SELECT * FROM managed_folders WHERE accountId = :account AND chatId = :chat ORDER BY name COLLATE NOCASE")
    fun observeFolders(account: Long, chat: Long): Flow<List<ManagedFolderEntity>>
    @Query("SELECT * FROM managed_folders WHERE accountId = :account AND chatId = :chat AND parentId IS :parent ORDER BY name COLLATE NOCASE")
    suspend fun childFolders(account: Long, chat: Long, parent: String?): List<ManagedFolderEntity>
    @Query("SELECT * FROM managed_folders WHERE id = :id AND accountId = :account AND chatId = :chat")
    suspend fun managedFolder(account: Long, chat: Long, id: String): ManagedFolderEntity?
    @Query("SELECT * FROM managed_folders WHERE accountId = :account AND chatId = :chat AND parentId IS :parent AND normalizedName = :name LIMIT 1")
    suspend fun siblingNamed(account: Long, chat: Long, parent: String?, name: String): ManagedFolderEntity?
    @Query("SELECT * FROM managed_folders WHERE accountId = :account AND chatId = :chat AND parentId IS :parent AND id != :except AND normalizedName = :name LIMIT 1")
    suspend fun duplicateSibling(account: Long, chat: Long, parent: String?, except: String, name: String): ManagedFolderEntity?
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertFolder(folder: ManagedFolderEntity)
    @Upsert suspend fun upsertFolder(folder: ManagedFolderEntity)
    @Query("DELETE FROM managed_folders WHERE id = :id AND accountId = :account AND chatId = :chat")
    suspend fun deleteFolder(account: Long, chat: Long, id: String)
    @Query("UPDATE cloud_files SET folderId = :folderId, folder = :folder WHERE `key` = :key")
    suspend fun assignFolder(key: String, folderId: String?, folder: String)
    @Query("UPDATE cloud_files SET name = :name WHERE `key` = :key AND accountId = :account AND chatId = :chat AND id = :id")
    suspend fun renameCloudFile(account: Long, chat: Long, key: String, id: String, name: String)
    @Query("SELECT * FROM cloud_files WHERE `key` = :key") suspend fun file(key: String): CloudFileEntity?
    @Query("SELECT * FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND sha256 = :hash LIMIT 1")
    suspend fun duplicate(accountId: Long, chatId: Long, hash: String): CloudFileEntity?
    @Upsert suspend fun upsertFiles(files: List<CloudFileEntity>)
    @Query("DELETE FROM cloud_files WHERE `key` = :key") suspend fun deleteFile(key: String)
    @Query("DELETE FROM cloud_files WHERE `key` = :key AND id = :id AND messageId = :messageId")
    suspend fun deleteFileIfUnchanged(key: String, id: String, messageId: Long): Int
    @Query("DELETE FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND messageId NOT IN (:ids)")
    suspend fun pruneIndex(accountId: Long, chatId: Long, ids: List<Long>)
    @Query("DELETE FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND indexGeneration != :generation")
    suspend fun pruneGeneration(accountId: Long, chatId: Long, generation: String)
    @Query("SELECT * FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND id = :id LIMIT 1")
    suspend fun byMetadataId(accountId: Long, chatId: Long, id: String): CloudFileEntity?
    @Query("SELECT * FROM transfers WHERE accountId = :accountId ORDER BY createdAt DESC LIMIT 300")
    fun observeTransfers(accountId: Long): Flow<List<TransferEntity>>
    /** Gallery asks only for the currently visible MediaStore identities; never use the capped Backup feed here. */
    @Query("SELECT t.*, b.size AS candidateSize, b.modifiedAt AS candidateModifiedAt, b.generationModified AS candidateGeneration FROM transfers t LEFT JOIN backup_candidates b ON b.id = t.id WHERE t.accountId = :account AND t.chatId = :chat AND t.direction = 'UPLOAD' AND t.sourceUri IN (:sourceUris) AND t.state != 'CANCELLED' ORDER BY t.createdAt DESC LIMIT 5000")
    fun observeGalleryTransfers(account: Long, chat: Long, sourceUris: List<String>): Flow<List<GalleryTransferRecord>>
    @Query("SELECT * FROM transfers WHERE id = :id") suspend fun transfer(id: String): TransferEntity?
    @Query("SELECT t.*, b.size AS candidateSize, b.modifiedAt AS candidateModifiedAt, b.generationModified AS candidateGeneration FROM transfers t LEFT JOIN backup_candidates b ON b.id = t.id WHERE t.accountId = :account AND t.chatId = :chat AND t.direction = 'UPLOAD' AND t.state = 'COMPLETED' AND t.sourceUri = :uri AND t.cloudKey = :cloudKey AND t.sha256 = :hash AND t.totalBytes = :size ORDER BY t.createdAt DESC LIMIT 1")
    suspend fun completedUploadForFreeUpSpace(account: Long, chat: Long, uri: String, cloudKey: String, hash: String, size: Long): GalleryTransferRecord?
    /** A restored MediaStore item has a new URI; its freshly hashed bytes can reuse the original verified upload evidence. */
    @Query("SELECT t.*, b.size AS candidateSize, b.modifiedAt AS candidateModifiedAt, b.generationModified AS candidateGeneration FROM transfers t LEFT JOIN backup_candidates b ON b.id = t.id WHERE t.accountId = :account AND t.chatId = :chat AND t.direction = 'UPLOAD' AND t.state = 'COMPLETED' AND t.cloudKey = :cloudKey AND t.sha256 = :hash AND t.totalBytes = :size ORDER BY t.createdAt DESC LIMIT 1")
    suspend fun completedUploadEvidenceForCloudFile(account: Long, chat: Long, cloudKey: String, hash: String, size: Long): GalleryTransferRecord?
    /** Bulk scoped evidence for background People discovery; avoids one Room round-trip per cloud photo. */
    @Query("SELECT t.*, b.size AS candidateSize, b.modifiedAt AS candidateModifiedAt, b.generationModified AS candidateGeneration FROM transfers t INNER JOIN cloud_files c ON c.`key` = t.cloudKey AND c.accountId = t.accountId AND c.chatId = t.chatId AND c.sha256 = t.sha256 AND c.size = t.totalBytes LEFT JOIN backup_candidates b ON b.id = t.id WHERE t.accountId = :account AND t.chatId = :chat AND t.direction = 'UPLOAD' AND t.state = 'COMPLETED' ORDER BY t.createdAt DESC")
    suspend fun completedPeopleUploads(account: Long, chat: Long): List<GalleryTransferRecord>
    @Query("SELECT * FROM transfers WHERE accountId = :account AND chatId = :chat AND sourceUri = :uri AND state != 'CANCELLED' LIMIT 1")
    suspend fun transferForSource(account: Long, chat: Long, uri: String): TransferEntity?
    @Query("SELECT EXISTS(SELECT 1 FROM transfers WHERE accountId = :account AND chatId = :chat AND direction = 'UPLOAD' AND sourceUri = :uri AND state NOT IN ('COMPLETED', 'CANCELLED'))")
    suspend fun hasUnresolvedUpload(account: Long, chat: Long, uri: String): Boolean
    @Query("SELECT * FROM transfers WHERE accountId = :account AND chatId = :chat AND cloudKey = :cloudKey AND direction = 'DOWNLOAD' AND state != 'CANCELLED' ORDER BY createdAt DESC LIMIT 1")
    suspend fun downloadForFile(account: Long, chat: Long, cloudKey: String): TransferEntity?
    @Query("SELECT * FROM transfers WHERE accountId = :accountId AND state NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun activeTransfers(accountId: Long): List<TransferEntity>
    @Query("SELECT id FROM transfers WHERE accountId = :accountId AND direction = 'UPLOAD' AND state = 'COMPLETED'")
    suspend fun completedUploadIds(accountId: Long): List<String>
    @Query("SELECT EXISTS(SELECT 1 FROM transfers t LEFT JOIN backup_candidates b ON b.id = t.id WHERE t.accountId = :accountId AND t.direction = 'UPLOAD' AND t.state = 'QUEUED' AND b.id IS NULL)")
    suspend fun hasQueuedUserUpload(accountId: Long): Boolean
    @Upsert suspend fun upsertTransfer(transfer: TransferEntity)
    @Query("UPDATE transfers SET state = :state, error = :error WHERE id = :id")
    suspend fun state(id: String, state: String, error: String? = null)
    @Query("UPDATE transfers SET state = :next, error = NULL WHERE id = :id AND state = :expected")
    suspend fun transition(id: String, expected: String, next: String): Int
    @Query("UPDATE transfers SET totalBytes = :size, stagedPath = :path, sha256 = :hash WHERE id = :id AND state = 'PREPARING'")
    suspend fun staged(id: String, size: Long, path: String, hash: String): Int
    @Query("UPDATE transfers SET pendingMessageId = :messageId WHERE id = :id AND state = 'UPLOADING'")
    suspend fun pending(id: String, messageId: Long): Int
    @Query("UPDATE transfers SET state = 'QUEUED', error = NULL, pendingMessageId = NULL, transferredBytes = 0 WHERE id = :id AND accountId = :account AND chatId = :chat AND direction = 'UPLOAD' AND state = 'FAILED' AND pendingMessageId = :expectedMessageId AND EXISTS (SELECT 1 FROM backup_candidates b WHERE b.id = transfers.id AND b.accountId = :account AND b.chatId = :chat)")
    suspend fun requeueAmbiguousBackupAfterConfirmedAbsence(id: String, account: Long, chat: Long, expectedMessageId: Long): Int
    @Query("UPDATE transfers SET state = 'COMPLETED', cloudKey = :cloudKey, transferredBytes = totalBytes, error = NULL WHERE id = :id")
    suspend fun completeUpload(id: String, cloudKey: String)
    @Query("UPDATE transfers SET transferredBytes = :bytes, totalBytes = :total WHERE id = :id")
    suspend fun progress(id: String, bytes: Long, total: Long)
    @Query("UPDATE cloud_files SET localPath = :path WHERE `key` = :key") suspend fun localPath(key: String, path: String)
    @Upsert suspend fun backup(record: BackupRecordEntity)
    @Query("SELECT * FROM backup_records WHERE accountId = :account AND chatId = :chat AND sha256 = :hash")
    suspend fun backupRecord(account: Long, chat: Long, hash: String): BackupRecordEntity?
    @Upsert suspend fun metadata(value: AppMetadataEntity)
    @Query("SELECT * FROM app_metadata WHERE `key` = :key") suspend fun metadata(key: String): AppMetadataEntity?
    @Query("UPDATE app_metadata SET value = :value WHERE `key` = :key AND value = :expected")
    suspend fun replaceMetadataIfUnchanged(key: String, expected: String, value: String): Int
    @Query("SELECT * FROM app_metadata WHERE substr(`key`, 1, length(:prefix)) = :prefix ORDER BY `key`") fun observeMetadataPrefix(prefix: String): Flow<List<AppMetadataEntity>>
    @Query("DELETE FROM app_metadata WHERE `key` = :key") suspend fun deleteMetadata(key: String)
    @Query("DELETE FROM app_metadata WHERE `key` = :key AND value = :expected")
    suspend fun deleteMetadataIfUnchanged(key: String, expected: String): Int
    @Transaction suspend fun confirm(file: CloudFile, transferId: String, reconciliation: Boolean = false) {
        val operation = requireNotNull(transfer(transferId))
        check(operation.accountId == file.accountId && operation.chatId == file.chatId)
        check(operation.state in setOf(TransferState.PREPARING.name, TransferState.VERIFYING.name) ||
            (reconciliation && operation.state in setOf(TransferState.FAILED.name, TransferState.CANCELLED.name))) { "This transfer cannot be confirmed." }
        val entity = CloudFileEntity.from(file)
        upsertFiles(listOf(entity))
        file.sha256?.let { backup(BackupRecordEntity(entity.key, file.accountId, file.chatId, it, entity.key, System.currentTimeMillis())) }
        completeUpload(transferId, entity.key)
    }

    // --- Albums ---
    @Query("SELECT a.*, (SELECT COUNT(*) FROM album_items i WHERE i.albumId = a.id) AS itemCount FROM albums a WHERE a.accountId = :account ORDER BY a.createdAt DESC")
    fun observeAlbumsWithCount(account: Long): Flow<List<AlbumWithCount>>

    @Query("SELECT * FROM albums WHERE accountId = :account ORDER BY createdAt DESC")
    fun observeAlbums(account: Long): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM albums WHERE id = :id AND accountId = :account")
    suspend fun album(account: Long, id: String): AlbumEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAlbum(album: AlbumEntity)

    @Upsert
    suspend fun upsertAlbum(album: AlbumEntity)

    @Query("UPDATE albums SET name = :name WHERE id = :id AND accountId = :account")
    suspend fun renameAlbum(account: Long, id: String, name: String)

    @Query("UPDATE albums SET coverMediaKey = :coverKey WHERE id = :id AND accountId = :account")
    suspend fun updateAlbumCover(account: Long, id: String, coverKey: String?)

    @Query("DELETE FROM album_items WHERE albumId = :id")
    suspend fun deleteAlbumItemsForAlbum(id: String)

    @Query("DELETE FROM albums WHERE id = :id AND accountId = :account")
    suspend fun deleteAlbumRecord(account: Long, id: String)

    @Transaction
    suspend fun deleteAlbum(account: Long, id: String) {
        deleteAlbumItemsForAlbum(id)
        deleteAlbumRecord(account, id)
    }

    @Query("SELECT * FROM album_items WHERE albumId = :albumId ORDER BY addedAt DESC")
    fun observeAlbumItems(albumId: String): Flow<List<AlbumItemEntity>>

    @Query("SELECT * FROM album_items WHERE albumId = :albumId ORDER BY addedAt DESC")
    suspend fun albumItems(albumId: String): List<AlbumItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumItems(items: List<AlbumItemEntity>): List<Long>

    @Query("DELETE FROM album_items WHERE albumId = :albumId AND mediaKey IN (:mediaKeys)")
    suspend fun removeAlbumItems(albumId: String, mediaKeys: List<String>)

    @Query("DELETE FROM album_items WHERE mediaKey IN (:mediaKeys)")
    suspend fun removeAlbumItemsByMediaKeys(mediaKeys: List<String>)

    @Query("SELECT mediaKey FROM album_items WHERE cloudKey = :cloudKey")
    suspend fun albumMediaKeysForCloud(cloudKey: String): List<String>

    // --- Bin ---
    @Query("SELECT * FROM binned_media WHERE accountId = :account ORDER BY binnedAt DESC")
    fun observeBinnedMedia(account: Long): Flow<List<BinnedMediaEntity>>

    @Query("SELECT * FROM binned_media WHERE accountId = :account ORDER BY binnedAt DESC")
    suspend fun binnedMedia(account: Long): List<BinnedMediaEntity>

    @Query("SELECT * FROM binned_media WHERE accountId = :account AND mediaKey = :mediaKey LIMIT 1")
    suspend fun binnedItem(account: Long, mediaKey: String): BinnedMediaEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBinnedMedia(items: List<BinnedMediaEntity>): List<Long>

    @Query("DELETE FROM binned_media WHERE accountId = :account AND mediaKey IN (:mediaKeys)")
    suspend fun deleteBinnedMedia(account: Long, mediaKeys: List<String>)

    @Query("SELECT mediaKey FROM binned_media WHERE accountId = :account AND cloudKey = :cloudKey")
    suspend fun binnedMediaKeysForCloud(account: Long, cloudKey: String): List<String>
}

@Database(entities = [CloudFileEntity::class, FolderEntity::class, ManagedFolderEntity::class, TransferEntity::class, BackupRecordEntity::class, AppMetadataEntity::class, BackupCandidateEntity::class, AlbumEntity::class, AlbumItemEntity::class, BinnedMediaEntity::class, PersonEntity::class, FaceSampleEntity::class, FaceScanEntity::class], version = 9, exportSchema = true)
abstract class VaultDatabase : RoomDatabase() {
    abstract fun dao(): VaultDao
    companion object {
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS people (id TEXT NOT NULL PRIMARY KEY, accountId INTEGER NOT NULL, chatId INTEGER NOT NULL, name TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_people_accountId_chatId ON people (accountId, chatId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS face_samples (id TEXT NOT NULL PRIMARY KEY, accountId INTEGER NOT NULL, chatId INTEGER NOT NULL, personId TEXT NOT NULL, mediaKey TEXT NOT NULL, features BLOB NOT NULL, x REAL NOT NULL, y REAL NOT NULL, width REAL NOT NULL, height REAL NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_face_samples_accountId_chatId ON face_samples (accountId, chatId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_face_samples_personId ON face_samples (personId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_face_samples_accountId_chatId_mediaKey ON face_samples (accountId, chatId, mediaKey)")
                db.execSQL("CREATE TABLE IF NOT EXISTS face_scans (accountId INTEGER NOT NULL, chatId INTEGER NOT NULL, mediaKey TEXT NOT NULL, signature TEXT NOT NULL, PRIMARY KEY(accountId, chatId, mediaKey))")
            }
        }
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS backup_candidates (id TEXT NOT NULL PRIMARY KEY, accountId INTEGER NOT NULL, chatId INTEGER NOT NULL, sourceUri TEXT NOT NULL, size INTEGER NOT NULL, modifiedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_backup_candidates_accountId_chatId ON backup_candidates (accountId, chatId)")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Supports the account/destination filter and date ordering used by the gallery.
                db.execSQL("CREATE INDEX IF NOT EXISTS index_cloud_files_accountId_chatId_createdAt ON cloud_files (accountId, chatId, createdAt)")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE backup_candidates ADD COLUMN generationModified INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_backup_candidates_accountId_chatId_sourceUri ON backup_candidates (accountId, chatId, sourceUri)")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cloud_files ADD COLUMN folderId TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS managed_folders (id TEXT NOT NULL PRIMARY KEY, accountId INTEGER NOT NULL, chatId INTEGER NOT NULL, parentId TEXT, name TEXT NOT NULL, normalizedName TEXT NOT NULL, createdAt INTEGER NOT NULL, modifiedAt INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_managed_folders_accountId_chatId_parentId_normalizedName ON managed_folders (accountId, chatId, parentId, normalizedName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_managed_folders_accountId_chatId_parentId ON managed_folders (accountId, chatId, parentId)")
                // Existing caption-derived labels stay intact. Legacy records remain at their
                // current logical paths until the user explicitly organizes them.
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Targeted gallery association lookup is indexed by account, destination and local URI.
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transfers_accountId_chatId_sourceUri ON transfers (accountId, chatId, sourceUri)")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS albums (id TEXT NOT NULL PRIMARY KEY, accountId INTEGER NOT NULL, name TEXT NOT NULL, createdAt INTEGER NOT NULL, coverMediaKey TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_albums_accountId ON albums (accountId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_albums_accountId_name ON albums (accountId, name)")

                db.execSQL("CREATE TABLE IF NOT EXISTS album_items (id TEXT NOT NULL PRIMARY KEY, albumId TEXT NOT NULL, mediaKey TEXT NOT NULL, deviceUri TEXT, cloudKey TEXT, addedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_album_items_albumId ON album_items (albumId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_album_items_albumId_mediaKey ON album_items (albumId, mediaKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_album_items_mediaKey ON album_items (mediaKey)")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS binned_media (id TEXT NOT NULL PRIMARY KEY, accountId INTEGER NOT NULL, chatId INTEGER NOT NULL, mediaKey TEXT NOT NULL, deviceUri TEXT, cloudKey TEXT, name TEXT NOT NULL, mimeType TEXT NOT NULL, size INTEGER NOT NULL, createdAt INTEGER NOT NULL, isVideo INTEGER NOT NULL, binnedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_binned_media_accountId ON binned_media (accountId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_binned_media_accountId_mediaKey ON binned_media (accountId, mediaKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_binned_media_cloudKey ON binned_media (cloudKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_binned_media_deviceUri ON binned_media (deviceUri)")
            }
        }
    }
}
