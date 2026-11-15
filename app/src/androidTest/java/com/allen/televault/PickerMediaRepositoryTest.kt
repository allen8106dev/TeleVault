package com.allen.televault

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.data.repository.VerifiedMediaCache
import com.allen.televault.domain.model.*
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class PickerMediaRepositoryTest {
    @Test fun externalReadsRequireVerifiedBytesAndRecheckScopeAfterDownload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".devicecheck"))
        val account = 807180029L
        val chat = -807180029L
        val prefs = VaultPreferences(context)
        val previous = prefs.destination(account)
        val db = Room.inMemoryDatabaseBuilder(context, VaultDatabase::class.java).build()
        val auth = MutableStateFlow(AuthState(AuthStep.READY, accountId = account))
        val original = File.createTempFile("picker-test-", ".txt", context.cacheDir).apply { writeText("verified original") }
        var changeAccountDuringDownload = false
        var downloads = 0
        val provider = Proxy.newProxyInstance(CloudStorageProvider::class.java.classLoader,
            arrayOf(CloudStorageProvider::class.java)) { _, method, _ ->
            when (method.name) {
                "getAuth" -> auth
                "currentAccountId" -> auth.value.accountId
                "verifyDestination" -> Destination(chat, "Test only")
                "download" -> {
                    downloads++
                    if (changeAccountDuringDownload) auth.value = AuthState(AuthStep.READY, accountId = account + 1)
                    original
                }
                else -> error("Unexpected provider call: ${method.name}")
            }
        } as CloudStorageProvider
        try {
            prefs.destination(account, chat)
            val repository = VaultRepository(context, provider, db.dao(), prefs, DeviceMediaRepository(context))
            val row = CloudFileEntity("$account:$chat:1", "picker-original", account, chat, 1, 1,
                "file.txt", "text/plain", original.length(), 1, 2, VerifiedMediaCache.digest(original))
            db.dao().upsertFiles(listOf(row))
            var delivered = false
            repository.pickerMedia(row) { assertEquals("verified original", it.readText()); delivered = true }
            assertTrue(delivered)
            assertEquals(1, downloads)

            val wrongHash = row.copy(sha256 = "ab".repeat(32))
            db.dao().upsertFiles(listOf(wrongHash))
            delivered = false
            assertTrue(runCatching { repository.pickerMedia(wrongHash) { delivered = true } }.isFailure)
            assertFalse(delivered)

            db.dao().upsertFiles(listOf(row))
            changeAccountDuringDownload = true
            assertTrue(runCatching { repository.pickerMedia(row) { delivered = true } }.isFailure)
            assertFalse(delivered)
            auth.value = AuthState(AuthStep.READY, accountId = account)
            changeAccountDuringDownload = false
            prefs.destination(account, chat - 1)
            val count = downloads
            assertTrue(runCatching { repository.pickerMedia(row) { delivered = true } }.isFailure)
            assertEquals(count, downloads)
            assertFalse(delivered)
        } finally {
            original.delete()
            prefs.destination(account, previous)
            db.close()
        }
    }
}
