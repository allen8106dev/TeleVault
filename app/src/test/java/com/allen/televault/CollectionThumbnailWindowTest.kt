package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.collections.collectionThumbnailWindow
import com.allen.televault.feature.photos.GalleryItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CollectionThumbnailWindowTest {
    private fun item(id: Int): GalleryItem {
        val file = CloudFileEntity("1:2:$id", "id$id", 1, 2, id.toLong(), 1,
            "image.jpg", "image/jpeg", 100, 1, 1, "hash")
        return GalleryItem("item$id", file.name, null, 1, false, "Cloud", cloud = file)
    }

    @Test fun onlyVisibleItemsAndNearbyNeighborsAreRequested() {
        val items = (0 until 100).map(::item)
        val (files, visible) = requireNotNull(collectionThumbnailWindow(items, listOf(50 to "item50", 51 to "item51")))
        assertEquals((44..57).map { "1:2:$it" }, files.map { it.key })
        assertEquals(setOf("1:2:50", "1:2:51"), visible)
    }

    @Test fun staleLayoutKeysDoNotRequestWrongThumbnails() {
        val items = (0 until 10).map(::item)
        assertNull(collectionThumbnailWindow(items, listOf(5 to "old-item", 20 to "item20")))
        val (_, visible) = requireNotNull(collectionThumbnailWindow(items, listOf(5 to "old-item", 6 to "item6")))
        assertEquals(setOf("1:2:6"), visible)
    }

    @Test fun deviceCopiesUseLocalPreviewsWithoutCloudRequests() {
        val items = (0 until 10).map { id -> item(id).let {
            if (id % 2 == 0) it.copy(deviceUri = "content://media/$id") else it
        } }
        val (files, visible) = requireNotNull(collectionThumbnailWindow(items, listOf(4 to "item4", 5 to "item5")))
        assertEquals(listOf("1:2:1", "1:2:3", "1:2:5", "1:2:7", "1:2:9"), files.map { it.key })
        assertEquals(setOf("1:2:5"), visible)
    }
}
