package com.allen.televault.domain.repository

import com.allen.televault.domain.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface AuthenticationRepository {
    val auth: StateFlow<AuthState>
    val accountInfo: StateFlow<AccountInfo?> get() = MutableStateFlow(null)
    fun start()
    suspend fun submit(value: String)
    suspend fun logout()
    suspend fun cancelLogin()
}

interface CloudStorageProvider : AuthenticationRepository {
    suspend fun currentAccountId(): Long
    suspend fun discoverDestinations(): List<Destination>
    suspend fun searchDestinations(name: String): List<Destination> =
        discoverDestinations().filter { it.title.contains(name, ignoreCase = true) }
    suspend fun verifyDestination(chatId: Long): Destination
    suspend fun createDestination(): Destination
    suspend fun createNamedDestination(title: String): Destination {
        require(title == "TeleVault")
        return createDestination()
    }
    suspend fun upload(chatId: Long, file: File, metadata: FileMetadata, onProgress: suspend (Long) -> Unit, onPending: suspend (Long) -> Unit): CloudFile
    /** Resolves one durable message reference left by an interrupted upload, when the provider supports it. */
    suspend fun resolvePendingUpload(chatId: Long, messageId: Long): CloudFile? = null
    suspend fun download(file: CloudFile, onProgress: suspend (Long) -> Unit): File
    /** Removes only local Telegram file-cache entries for the explicitly selected chat. */
    suspend fun optimizeLocalFileCache(chatId: Long, maxBytes: Long, ttlSeconds: Int, immunityDelaySeconds: Int): Long = 0L
    /** Returns Telegram's small generated thumbnail for a cloud message, when one exists. */
    suspend fun downloadThumbnail(file: CloudFile): ByteArray? = null
    suspend fun scan(chatId: Long, onPage: suspend (List<CloudFile>) -> Unit)
    /** Updates only TeleVault's versioned caption metadata; the cloud document bytes stay untouched. */
    suspend fun updateFolder(file: CloudFile, folder: String): CloudFile = error("Cloud folder metadata updates are unavailable.")
    suspend fun rename(file: CloudFile, name: String): CloudFile = error("Cloud file renaming is unavailable.")
    suspend fun delete(file: CloudFile)
    suspend fun resolve(file: CloudFile): CloudFile? {
        var found: CloudFile? = null
        scan(file.chatId) { page -> found = page.firstOrNull { it.messageId == file.messageId } ?: found }
        return found
    }
}
