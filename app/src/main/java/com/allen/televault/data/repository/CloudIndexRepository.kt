package com.allen.televault.data.repository

import com.allen.televault.data.local.AppMetadataEntity
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.VaultDao
import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.repository.CloudStorageProvider
import com.allen.televault.domain.usecase.CloudIndexStore
import com.allen.televault.domain.usecase.RebuildCloudIndex
import kotlinx.coroutines.sync.withPermit

/** Rebuilds the durable local index from complete, verified cloud metadata scans. */
internal class CloudIndexRepository(
    private val provider: CloudStorageProvider,
    private val dao: VaultDao,
    private val operationGate: BoundedOperationGate,
    private val folders: CloudFolderRepository,
) {
    suspend fun rebuild(chatId: Long) = operationGate.withPermit { rebuildLocked(chatId) }

    suspend fun rebuildLocked(chatId: Long) {
        val account = provider.currentAccountId()
        folders.resumePendingRenames(account, chatId)
        RebuildCloudIndex(provider, object : CloudIndexStore {
            override suspend fun writePage(files: List<CloudFile>, generation: String) {
                val entities = files.map { cloudFile ->
                    val entity = CloudFileEntity.from(cloudFile)
                    val previous = dao.file(entity.key)
                    val folderId = folders.ensureFolderPath(entity.accountId, entity.chatId, entity.folder)
                    entity.copy(
                        indexGeneration = generation,
                        folderId = folderId,
                        localPath = previous?.takeIf { it.sha256 == cloudFile.sha256 }?.localPath,
                    )
                }
                dao.upsertFiles(entities)
            }

            override suspend fun finish(accountId: Long, chatId: Long, generation: String) {
                dao.pruneGeneration(accountId, chatId, generation)
            }
        }).run(account, chatId)
        dao.metadata(AppMetadataEntity("last_index_$account:$chatId", System.currentTimeMillis().toString()))
    }
}
