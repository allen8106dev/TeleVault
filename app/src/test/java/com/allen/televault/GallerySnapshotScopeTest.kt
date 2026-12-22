package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.feature.photos.GallerySnapshotScope
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GallerySnapshotScopeTest {
    private val photo = DevicePhoto("content://media/1", "photo.jpg", "image/jpeg", 10, 42)
    private val cloud = CloudFileEntity("7:-100:1", "file-1", 7, -100, 1, 9, "photo.jpg", "image/jpeg", 42, 10, 10, "ab".repeat(32))

    @Test fun galleryReadinessScopeChangesWhenMediaStoreOrCloudInputsChange() {
        val device = listOf(photo)
        val files = listOf(cloud)
        val transfers = emptyList<com.allen.televault.data.local.GalleryTransferRecord>()
        val current = GallerySnapshotScope(7, -100, "All", device, files, transfers)

        assertEquals(current, GallerySnapshotScope(7, -100, "All", device, files, transfers))
        assertNotEquals(current, GallerySnapshotScope(7, -100, "All", listOf(photo.copy(uri = "content://media/2")), files, transfers))
        assertNotEquals(current, GallerySnapshotScope(7, -100, "All", device, listOf(cloud.copy(sha256 = "cd".repeat(32))), transfers))
        assertNotEquals(current, GallerySnapshotScope(7, -200, "All", device, files, transfers))
    }

    @Test fun completedSnapshotCanStayVisibleDuringSameViewRebuildOnly() {
        val snapshot = GallerySnapshotScope(7, -100, "All", listOf(photo), listOf(cloud), emptyList())
        val updatedInputs = GallerySnapshotScope(7, -100, "All", listOf(photo.copy(name = "renamed.jpg")), listOf(cloud.copy(name = "renamed.jpg")), emptyList())

        assertNotEquals(snapshot, updatedInputs)
        assertTrue(updatedInputs.canDisplayFor(7, -100, "All"))
        assertFalse(updatedInputs.canDisplayFor(8, -100, "All"))
        assertFalse(updatedInputs.canDisplayFor(7, -200, "All"))
        assertFalse(updatedInputs.canDisplayFor(7, -100, "Cloud"))
    }

    @Test fun aNewVerifiedLocalAssociationInvalidatesReadinessWithoutWalkingTheLibrary() {
        val device = listOf(photo)
        val files = listOf(cloud)
        val transfers = emptyList<com.allen.televault.data.local.GalleryTransferRecord>()
        val matches = mapOf(cloud.key to photo, "other" to photo)
        val current = GallerySnapshotScope(7, -100, "All", device, files, transfers, matches)
        assertEquals(current, GallerySnapshotScope(7, -100, "All", device, files, transfers, matches))
        assertNotEquals(current, GallerySnapshotScope(7, -100, "All", device, files, transfers, matches.toMap()))
        assertNotEquals(current, GallerySnapshotScope(7, -100, "All", device, files, transfers))
    }
}
