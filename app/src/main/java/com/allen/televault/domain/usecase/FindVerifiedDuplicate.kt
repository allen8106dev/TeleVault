package com.allen.televault.domain.usecase

import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.repository.CloudStorageProvider

/** A cached hash match is a candidate, never by itself a completed backup. */
class FindVerifiedDuplicate(private val provider: CloudStorageProvider) {
    suspend fun run(accountId: Long, chatId: Long, sha256: String, candidate: CloudFile?): CloudFile? {
        if (candidate == null || candidate.accountId != accountId || candidate.chatId != chatId || candidate.sha256 != sha256) return null
        require(provider.currentAccountId() == accountId)
        var verified: CloudFile? = null
        provider.scan(chatId) { page ->
            page.firstOrNull { it.accountId == accountId && it.chatId == chatId && it.messageId == candidate.messageId &&
                it.id == candidate.id && it.sha256 == sha256 && it.size == candidate.size }?.let { verified = it }
        }
        return verified
    }
}
