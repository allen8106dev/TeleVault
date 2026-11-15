package com.allen.televault

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.domain.model.*
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** Real Room evidence reads; unexpected Telegram calls fail instead of contacting a real account. */
class FreeUpAvailabilityRepositoryTest {
    @Test fun availabilityNeedsPersistedEvidenceAndRejectsPendingSendsAndScopeChanges() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".devicecheck"))
        val account = 807180019L
        val chat = -807180019L
        val prefs = VaultPreferences(context)
        val previous = prefs.destination(account)
        val db = Room.inMemoryDatabaseBuilder(context, VaultDatabase::class.java).build()
        val auth = MutableStateFlow(AuthState(AuthStep.READY, accountId = account))
        val provider = Proxy.newProxyInstance(CloudStorageProvider::class.java.classLoader,
            arrayOf(CloudStorageProvider::class.java)) { _, method, _ ->
            when (method.name) {
                "getAuth" -> auth
                "currentAccountId" -> auth.value.accountId
                else -> error("Unexpected provider call: ${method.name}")
            }
        } as CloudStorageProvider
        try {
            prefs.destination(account, chat)
            val repository = VaultRepository(context, provider, db.dao(), prefs, DeviceMediaRepository(context))
            repository.destination.value = Destination(chat, "Test only")
            val photo = DevicePhoto("content://media/external/images/media/42", "photo.jpg", "image/jpeg", 1, 42, 2)
            val hash = "ab".repeat(32)
            val file = CloudFileEntity("$account:$chat:1", "upload", account, chat, 1, 1,
                photo.name, photo.mimeType, photo.size, 1, 2, hash)
            val upload = TransferEntity("upload", account, chat, "UPLOAD", "COMPLETED", photo.name,
                photo.uri, photo.mimeType, photo.size, cloudKey = file.key, sha256 = hash)
            db.dao().upsertFiles(listOf(file))
            assertFalse(repository.canOfferFreeUpSpace(photo, file))
            db.dao().upsertTransfer(upload)
            assertFalse(repository.canOfferFreeUpSpace(photo, file))
            db.dao().backup(BackupRecordEntity("backup", account, chat, hash, file.key, 2))
            assertTrue(repository.canOfferFreeUpSpace(photo, file))
            db.dao().upsertTransfer(upload.copy(id = "pending", state = "UPLOADING", cloudKey = null))
            assertFalse(repository.canOfferFreeUpSpace(photo, file))
            db.dao().upsertTransfer(upload.copy(id = "pending", state = "CANCELLED"))
            assertTrue(repository.canOfferFreeUpSpace(photo, file))
            assertFalse(repository.canOfferFreeUpSpace(photo, file.copy(sha256 = "cd".repeat(32))))
            auth.value = AuthState(AuthStep.READY, accountId = account + 1)
            assertFalse(repository.canOfferFreeUpSpace(photo, file))
        } finally {
            prefs.destination(account, previous)
            db.close()
        }
    }
}
