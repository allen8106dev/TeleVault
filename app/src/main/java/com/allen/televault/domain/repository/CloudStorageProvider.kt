package com.allen.televault.domain.repository

import com.allen.televault.domain.model.*
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface AuthenticationRepository {
    val auth: StateFlow<AuthState>
    fun start()
    suspend fun submit(value: String)
    suspend fun logout()
    suspend fun cancelLogin()
}

interface CloudStorageProvider : AuthenticationRepository {
    suspend fun currentAccountId(): Long
    suspend fun discoverDestinations(): List<Destination>
    suspend fun verifyDestination(chatId: Long): Destination
    suspend fun createDestination(): Destination
    suspend fun upload(chatId: Long, file: File, metadata: FileMetadata, onProgress: suspend (Long) -> Unit, onPending: suspend (Long) -> Unit): CloudFile
    suspend fun download(file: CloudFile, onProgress: suspend (Long) -> Unit): File
    suspend fun scan(chatId: Long, onPage: suspend (List<CloudFile>) -> Unit)
    suspend fun delete(file: CloudFile)
}
