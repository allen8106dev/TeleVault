package com.allen.televault.data.local

import androidx.room.*
import com.allen.televault.domain.model.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "cloud_files", indices = [Index(value = ["accountId", "chatId", "messageId"], unique = true), Index(value = ["accountId", "chatId", "sha256"]), Index("createdAt")])
data class CloudFileEntity(
    @PrimaryKey val key: String,
    val id: String, val accountId: Long, val chatId: Long, val messageId: Long,
    val telegramFileId: Int, val name: String, val mimeType: String, val size: Long,
    val createdAt: Long, val uploadedAt: Long, val sha256: String?, val folder: String = "",
    val localPath: String? = null, val indexGeneration: String = "",
) {
    fun model() = CloudFile(id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath)
    companion object { fun from(file: CloudFile) = with(file) {
        CloudFileEntity("$accountId:$chatId:$messageId", id, accountId, chatId, messageId, telegramFileId, name, mimeType, size, createdAt, uploadedAt, sha256, folder, localPath)
    } }
}

@Entity(tableName = "folders", indices = [Index(value = ["accountId", "path"], unique = true)])
data class FolderEntity(@PrimaryKey val id: String, val accountId: Long, val path: String)

@Entity(tableName = "transfers", indices = [Index("accountId"), Index("state")])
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

@Dao
interface VaultDao {
    @Query("SELECT * FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId ORDER BY createdAt DESC")
    fun observeFiles(accountId: Long, chatId: Long): Flow<List<CloudFileEntity>>
    @Query("SELECT * FROM cloud_files WHERE `key` = :key") suspend fun file(key: String): CloudFileEntity?
    @Query("SELECT * FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND sha256 = :hash LIMIT 1")
    suspend fun duplicate(accountId: Long, chatId: Long, hash: String): CloudFileEntity?
    @Upsert suspend fun upsertFiles(files: List<CloudFileEntity>)
    @Query("DELETE FROM cloud_files WHERE `key` = :key") suspend fun deleteFile(key: String)
    @Query("DELETE FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND messageId NOT IN (:ids)")
    suspend fun pruneIndex(accountId: Long, chatId: Long, ids: List<Long>)
    @Query("DELETE FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND indexGeneration != :generation")
    suspend fun pruneGeneration(accountId: Long, chatId: Long, generation: String)
    @Query("SELECT * FROM cloud_files WHERE accountId = :accountId AND chatId = :chatId AND id = :id LIMIT 1")
    suspend fun byMetadataId(accountId: Long, chatId: Long, id: String): CloudFileEntity?
    @Query("SELECT * FROM transfers WHERE accountId = :accountId ORDER BY createdAt DESC LIMIT 300")
    fun observeTransfers(accountId: Long): Flow<List<TransferEntity>>
    @Query("SELECT * FROM transfers WHERE id = :id") suspend fun transfer(id: String): TransferEntity?
    @Query("SELECT * FROM transfers WHERE accountId = :accountId AND state NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun activeTransfers(accountId: Long): List<TransferEntity>
    @Upsert suspend fun upsertTransfer(transfer: TransferEntity)
    @Query("UPDATE transfers SET state = :state, error = :error WHERE id = :id")
    suspend fun state(id: String, state: String, error: String? = null)
    @Query("UPDATE transfers SET state = :next, error = NULL WHERE id = :id AND state = :expected")
    suspend fun transition(id: String, expected: String, next: String): Int
    @Query("UPDATE transfers SET totalBytes = :size, stagedPath = :path, sha256 = :hash WHERE id = :id AND state = 'PREPARING'")
    suspend fun staged(id: String, size: Long, path: String, hash: String): Int
    @Query("UPDATE transfers SET pendingMessageId = :messageId WHERE id = :id AND state = 'UPLOADING'")
    suspend fun pending(id: String, messageId: Long): Int
    @Query("UPDATE transfers SET state = 'COMPLETED', cloudKey = :cloudKey, transferredBytes = totalBytes, error = NULL WHERE id = :id")
    suspend fun completeUpload(id: String, cloudKey: String)
    @Query("UPDATE transfers SET transferredBytes = :bytes, totalBytes = :total WHERE id = :id")
    suspend fun progress(id: String, bytes: Long, total: Long)
    @Query("UPDATE cloud_files SET localPath = :path WHERE `key` = :key") suspend fun localPath(key: String, path: String)
    @Upsert suspend fun backup(record: BackupRecordEntity)
    @Upsert suspend fun metadata(value: AppMetadataEntity)
    @Query("SELECT * FROM app_metadata WHERE `key` = :key") suspend fun metadata(key: String): AppMetadataEntity?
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
}

@Database(entities = [CloudFileEntity::class, FolderEntity::class, TransferEntity::class, BackupRecordEntity::class, AppMetadataEntity::class], version = 1, exportSchema = true)
abstract class VaultDatabase : RoomDatabase() { abstract fun dao(): VaultDao }
