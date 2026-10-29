package com.allen.televault.data.repository

import com.allen.televault.data.local.GalleryTransferRecord
import com.allen.televault.data.local.VaultDao
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.domain.model.CloudStorageStats
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.withPermit

/** Account/destination-scoped read APIs for the durable cloud catalog and transfer history. */
internal class CloudCatalogRepository(
    private val dao: VaultDao,
    private val provider: CloudStorageProvider,
    private val operationGate: BoundedOperationGate,
) {
    fun files(account: Long, chat: Long) = dao.observeFiles(account, chat)
    fun storageStats(account: Long, chat: Long): Flow<CloudStorageStats> =
        if (account == 0L || chat == 0L) flowOf(CloudStorageStats(0, 0L)) else dao.observeStorageStats(account, chat)
    fun folders(account: Long, chat: Long) = dao.observeFolders(account, chat)
    fun transfers(account: Long) = dao.observeTransfers(account)
    suspend fun delete(file: CloudFileEntity) = operationGate.withPermit {
        check(provider.currentAccountId() == file.accountId)
        provider.delete(file.model())
        dao.deleteFile(file.key)
    }
    fun galleryTransfers(account: Long, chat: Long, sourceUris: List<String>): Flow<List<GalleryTransferRecord>> =
        if (account == 0L || chat == 0L || sourceUris.isEmpty()) flowOf(emptyList())
        else dao.observeGalleryTransfers(account, chat, sourceUris.distinct().take(500))
}
