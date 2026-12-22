package com.allen.televault.data.repository

import com.allen.televault.data.local.GalleryTransferRecord
import com.allen.televault.data.local.VaultDao
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.AppMetadataEntity
import com.allen.televault.domain.model.CloudStorageStats
import com.allen.televault.domain.model.CloudOperationException
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit

/** Account/destination-scoped read APIs for the durable cloud catalog and transfer history. */
internal class CloudCatalogRepository(
    private val dao: VaultDao,
    private val provider: CloudStorageProvider,
    private val operationGate: BoundedOperationGate,
    private val selectedDestination: () -> Long?,
    private val bootCount: () -> Int,
) {
    private fun starPrefix(account: Long, chat: Long) = "star_${account}_${chat}:"
    fun starred(account: Long, chat: Long) = dao.observeMetadataPrefix(starPrefix(account, chat))
        .distinctUntilChanged().map { rows -> rows.map { it.value }.toSet() }
        .distinctUntilChanged().flowOn(Dispatchers.Default)
    suspend fun star(file: CloudFileEntity, starred: Boolean) {
        check(provider.currentAccountId() == file.accountId && selectedDestination() == file.chatId)
        val key = starPrefix(file.accountId, file.chatId) + file.key
        if (starred) dao.metadata(AppMetadataEntity(key, file.key)) else dao.deleteMetadata(key)
    }
    fun files(account: Long, chat: Long) = dao.observeFiles(account, chat).distinctUntilChanged().flowOn(Dispatchers.Default)
    fun storageStats(account: Long, chat: Long): Flow<CloudStorageStats> =
        if (account == 0L || chat == 0L) flowOf(CloudStorageStats(0, 0L)) else dao.observeStorageStats(account, chat)
    fun folders(account: Long, chat: Long) = dao.observeFolders(account, chat).distinctUntilChanged().flowOn(Dispatchers.Default)
    fun transfers(account: Long) = dao.observeTransfers(account).distinctUntilChanged().flowOn(Dispatchers.Default)
    suspend fun delete(file: CloudFileEntity) = operationGate.withPermit {
        check(provider.currentAccountId() == file.accountId)
        check(selectedDestination() == file.chatId) { "Choose the storage that owns this file before deleting it." }
        val key = "cooldown_${file.accountId}"
        val raw = dao.metadata(key)?.value
        check(raw != "unknown") { "Telegram requested a cooldown. Wait before deleting files." }
        val deadline = BackupCooldown.deadline(raw)
        check(deadline == null || BackupCooldown.remainingMillis(deadline, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime(), bootCount()) == 0L) { "Telegram requested a cooldown. Wait before deleting files." }
        try { provider.delete(file.model()) }
        catch (error: CloudOperationException) {
            if (error.rateLimited) dao.metadata(AppMetadataEntity(key, error.retryAfterSeconds?.let {
                BackupCooldown.extend(raw, it, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime(), bootCount())
            } ?: "unknown"))
            throw error
        }
        dao.deleteFileIfUnchanged(file.key, file.id, file.messageId)
        dao.deleteMetadata(starPrefix(file.accountId, file.chatId) + file.key)
    }
    fun galleryTransfers(account: Long, chat: Long, sourceUris: List<String>): Flow<List<GalleryTransferRecord>> =
        if (account == 0L || chat == 0L || sourceUris.isEmpty()) flowOf(emptyList())
        else dao.observeGalleryTransfers(account, chat, sourceUris.distinct().take(500))
}
