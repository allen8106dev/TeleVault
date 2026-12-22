package com.allen.televault

import com.allen.televault.data.local.*
import com.allen.televault.data.repository.*
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class CloudCatalogObservationTest {
    @Test fun unrelatedInvalidationsAreSuppressedWhileMetadataAndLocalCopyChangesStillReachTheUi() = runBlocking {
        val file = CloudFileEntity("7:-100:1", "file-1", 7, -100, 1, 9, "photo.jpg", "image/jpeg", 42, 10, 10, "ab".repeat(32))
        val renamed = file.copy(name = "renamed.jpg")
        val downloaded = renamed.copy(localPath = "content://media/images/42")
        var queryScope: Pair<Long, Long>? = null
        val dao = Proxy.newProxyInstance(VaultDao::class.java.classLoader, arrayOf(VaultDao::class.java)) { _, method, args ->
            check(method.name == "observeFiles")
            queryScope = args!![0] as Long to args[1] as Long
            flowOf(listOf(file), listOf(file.copy()), listOf(renamed), listOf(renamed.copy()), listOf(downloaded))
        } as VaultDao
        val provider = Proxy.newProxyInstance(CloudStorageProvider::class.java.classLoader, arrayOf(CloudStorageProvider::class.java)) { _, _, _ ->
            error("Catalog observation must not make a network call")
        } as CloudStorageProvider
        val repository = CloudCatalogRepository(dao, provider, BoundedOperationGate(), { -100L }, { 0 })
        val observed = repository.files(7, -100).toList()
        assertEquals(7L to -100L, queryScope)
        assertEquals(listOf(listOf(file), listOf(renamed), listOf(downloaded)), observed)
    }
}
