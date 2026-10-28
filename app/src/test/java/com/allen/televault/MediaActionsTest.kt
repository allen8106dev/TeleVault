package com.allen.televault

import com.allen.televault.data.local.GallerySelectable
import com.allen.televault.data.local.GallerySelection
import com.allen.televault.data.local.GallerySelectionModel
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.domain.usecase.ThumbnailWindow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaActionsTest {
    private fun photo(index: Int, video: Boolean = false) = DevicePhoto(
        "media:$index", if (video) "clip-$index.mp4" else "photo-$index.jpg",
        if (video) "video/mp4" else "image/jpeg", index.toLong(), 1024,
    )

    @Test fun longPressSelectsAndAdditionalLongPressPreservesSelection() = runBlocking {
        val model = GallerySelectionModel()
        model.updateMedia(
            listOf(
                GallerySelectable("photo", 10, isVideo = false, deviceUri = "media:1"),
                GallerySelectable("video", 20, isVideo = true, cloudKey = "7:-100:1"),
            ),
            mapOf("media:1" to photo(1)),
        ) { "May" }
        model.toggle("photo")
        assertEquals(1, model.summary.value.selectedCount)
        assertTrue(model.itemState("photo").value)
        model.toggle("video")
        assertEquals(2, model.summary.value.selectedCount)
        assertTrue(model.itemState("photo").value)
        assertTrue(model.itemState("video").value)
        assertEquals(30L, model.summary.value.selectedBytes)
        model.toggle("photo")
        assertEquals(1, model.summary.value.selectedCount)
        assertFalse(model.itemState("photo").value)
    }

    @Test fun emptySnapshotDoesNotClearAnActiveSelection() = runBlocking {
        val model = GallerySelectionModel()
        model.updateDataset(listOf(photo(1), photo(2))) { "May" }
        model.toggle("media:1")
        model.updateDataset(emptyList()) { "May" }
        assertEquals(1, model.summary.value.selectedCount)
        assertTrue(model.itemState("media:1").value)
    }

    @Test fun selectKeysOnlyTouchesCurrentDataset() = runBlocking {
        val model = GallerySelectionModel()
        model.updateDataset(listOf(photo(1), photo(2))) { "May" }
        model.selectKeys(listOf("media:1", "missing"))
        assertEquals(1, model.summary.value.selectedCount)
        assertEquals("media:1", model.selectedPhotos().single().uri)
    }

    @Test fun clearingSelectionReportsZeroCount() = runBlocking {
        val model = GallerySelectionModel()
        model.updateDataset(listOf(photo(1))) { "May" }
        model.toggle("media:1")
        model.clear()
        assertEquals(0, model.summary.value.selectedCount)
        assertFalse(model.itemState("media:1").value)
    }

    @Test fun albumCoverWindowsSurviveAnEmptyPhotosConsumer() {
        val merged = ThumbnailWindow.mergeConsumers(mapOf("photos" to emptyList(), "album:1" to listOf("cloud-a", "cloud-b")))
        assertEquals(setOf("cloud-a", "cloud-b"), merged)
        assertTrue(ThumbnailWindow.mergeConsumers(mapOf("photos" to emptyList())).isEmpty())
    }

    @Test fun lightweightToggleStillPreservesOtherMonths() {
        val selected = GallerySelection.toggle(setOf("photo", "video"), "photo")
        assertEquals(setOf("video"), selected)
    }
}
