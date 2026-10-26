package com.allen.televault

import com.allen.televault.domain.model.*
import com.allen.televault.domain.usecase.DiscoverBackupMedia
import com.allen.televault.data.local.MediaAccess
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BackupDiscoveryTest {
    private val photo = DevicePhoto("content://media/images/1", "same.jpg", "image/jpeg", 1000, 42, 2000, "Camera")
    @Test fun repeatedDiscoveryHasStableScopedIdentity() {
        val id = BackupPolicy.identity(7, -100, photo)
        assertEquals(id, BackupPolicy.identity(7, -100, photo.copy()))
        assertNotEquals(id, BackupPolicy.identity(8, -100, photo))
        assertNotEquals(id, BackupPolicy.identity(7, -200, photo))
    }
    @Test fun changedMetadataRequiresNewContentCheck() {
        val id = BackupPolicy.identity(7, -100, photo)
        assertNotEquals(id, BackupPolicy.identity(7, -100, photo.copy(size = 43)))
        assertNotEquals(id, BackupPolicy.identity(7, -100, photo.copy(modifiedAt = 3000)))
        assertNotEquals(id, BackupPolicy.identity(7, -100, photo.copy(generationModified = 9)))
        assertNotEquals(id, BackupPolicy.identity(7, -100, photo.copy(uri = "content://media/images/2")))
    }
    @Test fun identicalNamesDoNotMergeDistinctDeviceFiles() {
        assertNotEquals(BackupPolicy.identity(7, -100, photo), BackupPolicy.identity(7, -100, photo.copy(uri = "content://media/images/9")))
    }
    @Test fun videoRequiresConsentAndFoldersFilterDiscovery() {
        val video = photo.copy(mimeType = "video/mp4")
        assertFalse(BackupPolicy.eligible(video, false, emptySet()))
        assertTrue(BackupPolicy.eligible(video, true, setOf("Camera")))
        assertFalse(BackupPolicy.eligible(photo, true, setOf("Screenshots")))
        assertFalse(BackupPolicy.eligible(photo.copy(size = 0), true, emptySet()))
        assertFalse(BackupPolicy.eligible(photo.copy(size = FileMetadata.MAX_FILE_SIZE + 1), true, emptySet()))
    }
    @Test fun selectedAccessNeverMeansEntireLibraryAccess() {
        val partial = MediaAccess(false, false, true)
        assertTrue(partial.any); assertFalse(partial.full(false)); assertFalse(partial.full(true))
        assertTrue(MediaAccess(true, false, false).full(false))
        assertFalse(MediaAccess(true, false, false).full(true))
    }
    @Test fun failedScanRetainsCandidatesWithoutAdvancingCheckpoint() = runBlocking {
        val rows = mutableMapOf<String, DevicePhoto>(); var checkpoint = false
        try {
            DiscoverBackupMedia().run(7, -100, false, emptySet(), scan = { page -> page(listOf(photo)); throw IOException("offline") },
                persist = { id, media -> rows.putIfAbsent(id, media) == null }, checkpoint = { checkpoint = true })
            fail("Expected failure")
        } catch (_: IOException) { }
        assertEquals(1, rows.size); assertFalse(checkpoint)
    }
    @Test fun rescanAndIncrementalOverlapDoNotDuplicateCandidates() = runBlocking {
        val rows = mutableMapOf<String, DevicePhoto>(); var checkpoints = 0
        repeat(2) {
            DiscoverBackupMedia().run(7, -100, true, emptySet(), scan = { page -> page(listOf(photo, photo.copy(uri = "content://media/video/2", mimeType = "video/mp4"))) },
                persist = { id, media -> rows.putIfAbsent(id, media) == null }, checkpoint = { checkpoints++ })
        }
        assertEquals(2, rows.size); assertEquals(2, checkpoints)
    }
    @Test fun unchangedConfirmedCandidatesAreReusedWithoutQueueCreation() = runBlocking {
        val known = mutableSetOf<String>()
        val first = DiscoverBackupMedia().run(7, -100, false, emptySet(), scan = { page -> page(listOf(photo)) },
            persist = { id, _ -> known.add(id) }, checkpoint = {})
        val resumed = DiscoverBackupMedia().run(7, -100, false, emptySet(), scan = { page -> page(listOf(photo)) },
            persist = { id, _ -> known.add(id) }, checkpoint = {})
        assertEquals(1, first.added)
        assertEquals(0, resumed.added)
        assertEquals(1, resumed.eligible)
    }
    @Test fun generationChangeCreatesDistinctCandidateForSameMediaStoreUri() {
        assertEquals(BackupPolicy.identity(7, -100, photo),
            BackupPolicy.identity(7, -100, photo.copy(generationModified = 0)))
        assertNotEquals(BackupPolicy.identity(7, -100, photo),
            BackupPolicy.identity(7, -100, photo.copy(generationModified = 12)))
    }
    @Test fun interruptedSendsCannotBeAutomaticallyRequeued() {
        assertFalse(BackupPolicy.canSafelyRequeue("UPLOADING", Long.MIN_VALUE))
        assertFalse(BackupPolicy.canSafelyRequeue("FAILED", 123))
        assertFalse(BackupPolicy.canSafelyRequeue("CANCELLED", null))
        assertFalse(BackupPolicy.canSafelyRequeue("COMPLETED", null))
        assertTrue(BackupPolicy.canSafelyRequeue("PREPARING", null))
    }
}
