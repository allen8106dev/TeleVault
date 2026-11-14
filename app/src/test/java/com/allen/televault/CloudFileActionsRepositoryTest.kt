package com.allen.televault

import com.allen.televault.data.local.*
import com.allen.televault.data.repository.*
import com.allen.televault.domain.model.*
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID

class CloudFileActionsRepositoryTest {
    private val file = CloudFileEntity.from(CloudFile(UUID.randomUUID().toString(),7,-100,123,1,"Old.jpg","image/jpeg",42,100,200,"ab".repeat(32)))
    private var removed = false
    private var renamed: String? = null
    private var cooldown: String? = null
    private var sends = 0
    private fun dao(): VaultDao = Proxy.newProxyInstance(VaultDao::class.java.classLoader,arrayOf(VaultDao::class.java)) { _,method,args ->
        when(method.name) {
            "metadata" -> if (args?.firstOrNull() is String) cooldown?.let { AppMetadataEntity("cooldown_7",it) } else Unit
            "deleteFileIfUnchanged" -> { removed=true; 1 }
            "deleteMetadata" -> Unit
            "renameCloudFile" -> { renamed=args!![4] as String; Unit }
            else -> error("Unexpected DAO call ${method.name}")
        }
    } as VaultDao
    private fun provider(delete: () -> Unit = {}, rename: (CloudFile,String) -> CloudFile = { current,name -> current.copy(name=name) }): CloudStorageProvider =
        testProvider(delete,rename)
    private fun testProvider(onDelete: () -> Unit, onRename: (CloudFile,String) -> CloudFile) = object : CloudStorageProvider {
        override val auth=MutableStateFlow(AuthState(AuthStep.READY,accountId=7))
        override fun start() = Unit
        override suspend fun submit(value: String) = error("unused")
        override suspend fun logout() = error("unused")
        override suspend fun cancelLogin() = error("unused")
        override suspend fun currentAccountId() = 7L
        override suspend fun discoverDestinations(): List<Destination> = error("unused")
        override suspend fun verifyDestination(chatId: Long) = Destination(chatId,"Private vault")
        override suspend fun createDestination(): Destination = error("unused")
        override suspend fun upload(chatId: Long,file: java.io.File,metadata: FileMetadata,onProgress: suspend (Long)->Unit,onPending: suspend (Long)->Unit): CloudFile = error("unused")
        override suspend fun download(file: CloudFile,onProgress: suspend (Long)->Unit): java.io.File = error("unused")
        override suspend fun scan(chatId: Long,onPage: suspend (List<CloudFile>)->Unit) = error("unused")
        override suspend fun delete(file: CloudFile) { sends++; assertFalse(removed); onDelete() }
        override suspend fun rename(file: CloudFile,name: String): CloudFile { sends++; return onRename(file,name) }
    }

    @Test fun failedAndCancelledDeletesPreserveTheCachedRecord() {
        listOf(java.io.IOException("offline"),CancellationException("stopped")).forEach { error ->
            val repository = CloudCatalogRepository(dao(),provider(delete={throw error}),BoundedOperationGate(),{-100},{0})
            assertThrows(error.javaClass) { runBlocking { repository.delete(file) } }
            assertFalse(removed)
        }
    }
    @Test fun successfulDeleteRemovesTheCacheOnlyAfterServerSuccess() = runBlocking {
        CloudCatalogRepository(dao(),provider(),BoundedOperationGate(),{-100},{0}).delete(file)
        assertEquals(1,sends); assertTrue(removed)
    }
    @Test fun changedDestinationAndUnknownCooldownPreventTheCloudDelete() {
        val repository = CloudCatalogRepository(dao(),provider(),BoundedOperationGate(),{-200},{0})
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.delete(file) } }
        assertEquals(0,sends); assertFalse(removed)
        cooldown="unknown"
        assertThrows(IllegalStateException::class.java) { runBlocking { CloudCatalogRepository(dao(),provider(),BoundedOperationGate(),{-100},{0}).delete(file) } }
        assertEquals(0,sends)
    }
    @Test fun confirmedRenameUpdatesOnlyTheNameAndUnconfirmedContentDoesNotUpdateCache() = runBlocking {
        val destination=MutableStateFlow<Destination?>(Destination(-100,"Vault"))
        CloudFolderRepository(provider(),dao(),destination,BoundedOperationGate(),{0}).renameFile(file,"New.jpg")
        assertEquals("New.jpg",renamed)
        renamed=null
        val corrupt=provider(rename={ current,name -> current.copy(name=name,sha256="cd".repeat(32)) })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { CloudFolderRepository(corrupt,dao(),destination,BoundedOperationGate(),{0}).renameFile(file,"Other.jpg") } }
        assertNull(renamed)
    }
}
