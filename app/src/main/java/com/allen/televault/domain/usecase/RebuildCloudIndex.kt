package com.allen.televault.domain.usecase

import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.repository.CloudStorageProvider
import java.util.UUID

interface CloudIndexStore {
    suspend fun writePage(files: List<CloudFile>, generation: String)
    suspend fun finish(accountId: Long, chatId: Long, generation: String)
}

/** Partial scans can add verified records, but cannot remove any previous cached record. */
class RebuildCloudIndex(private val provider: CloudStorageProvider, private val store: CloudIndexStore) {
    suspend fun run(accountId: Long, chatId: Long) {
        require(provider.currentAccountId() == accountId) { "The connected account changed." }
        val generation = UUID.randomUUID().toString()
        provider.scan(chatId) { files ->
            require(files.all { it.accountId == accountId && it.chatId == chatId && it.messageId > 0 && it.size > 0 }) { "Cloud scan returned a record from an unexpected destination." }
            store.writePage(files, generation)
        }
        require(provider.currentAccountId() == accountId) { "The connected account changed while rebuilding." }
        store.finish(accountId, chatId, generation)
    }
}
