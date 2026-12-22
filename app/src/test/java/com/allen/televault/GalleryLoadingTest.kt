package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.feature.photos.*
import org.junit.Assert.*
import org.junit.Test

class GalleryLoadingTest {
    @Test fun preloadIsSmallDirectionalAndNeverWrapsAtEitherEdge() {
        assertEquals(listOf(21, 22, 23), nearbyPhotos(10, 20, 2000, 3, true, true).toList())
        assertEquals(listOf(9, 8, 7, 6, 5, 4), nearbyPhotos(10, 20, 2000, 3, false, false).toList())
        assertEquals(listOf(1, 0), nearbyPhotos(2, 12, 15, 4, false, false).toList())
        assertEquals(listOf(13, 14), nearbyPhotos(2, 12, 15, 4, true, false).toList())
        assertTrue(nearbyPhotos(0, 14, 15, 4, true, true).none())
        assertTrue(nearbyPhotos(0, 0, 0, 4, true, true).none())
    }
    @Test fun viewerUsesTheSameScreenSizeAcrossRotationAndCapsZoomDecodes() {
        assertEquals(1920, displaySide(1080, 1920, false))
        assertEquals(1920, displaySide(1920, 1080, false))
        assertEquals(2048, displaySide(4096, 3072, false))
        assertEquals(3072, displaySide(4096, 3072, true))
        assertEquals(1600, displaySide(400, 800, true))
    }
    @Test fun localPreviewSurvivesBadgeChangesButInvalidatesWhenTheBytesChange() {
        val photo = DevicePhoto("content://test/1", "test.jpg", "image/jpeg", 1, modifiedAt = 1)
        val item = GalleryItem(photo.uri, photo.name, photo.uri, 1, false, "On device", deviceUri = photo.uri, devicePhoto = photo)
        assertEquals(item.previewKey(), item.copy(status = "Backing up").previewKey())
        assertNotEquals(item.previewKey(), item.copy(devicePhoto = photo.copy(modifiedAt = 2)).previewKey())
        assertNotEquals(item.previewKey(), item.copy(devicePhoto = photo.copy(generationModified = 2)).previewKey())
    }
    @Test fun cloudPreviewAndDisplayIdentitiesAreScopedAndVersioned() {
        val file = CloudFileEntity("1:2:3", "id", 1, 2, 3, 1, "photo.jpg", "image/jpeg", 42, 1, 1, "hash")
        val item = GalleryItem(file.key, file.name, null, 1, false, "Stored in cloud", cloud = file)
        for (changed in listOf(file.copy(accountId = 2), file.copy(chatId = 3), file.copy(messageId = 4),
            file.copy(id = "other"), file.copy(sha256 = "other"))) {
            assertNotEquals(item.previewKey(), item.copy(cloud = changed).previewKey())
        }
    }
}
