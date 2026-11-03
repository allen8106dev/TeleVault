package com.allen.televault

import com.allen.televault.data.local.GallerySelectionModel
import com.allen.televault.data.local.GallerySelectable
import com.allen.televault.domain.model.DevicePhoto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GallerySelectionModelTest {
    private fun photo(index: Int) = DevicePhoto("media:$index", "photo-$index.jpg", "image/jpeg", index.toLong(), 1024)

    @Test fun globalAndMonthSelectionCoverTenThousandItemsIncludingUnloadedOnes() = runBlocking {
        val model = GallerySelectionModel()
        val items = (0 until 10_000).map(::photo)
        model.updateDataset(items) { if (it.createdAt < 5_000) "May" else "June" }
        model.toggleGroup("May")
        assertEquals(5_000, model.summary.value.selectedCount)
        assertEquals(5_000L * 1024L, model.summary.value.selectedBytes)
        assertEquals(5_000, model.groupState("May").value.selectedCount)
        model.selectAll()
        assertTrue(model.summary.value.allSelected)
        assertTrue(model.itemState("media:9999").value)
        assertEquals(10_000L * 1024L, model.summary.value.selectedBytes)

        model.deselectAll()
        assertEquals(0, model.summary.value.selectedCount)
        assertFalse(model.itemState("media:9999").value)
    }

    @Test fun individualToggleUpdatesAggregatesAndRemovedItemsArePruned() = runBlocking {
        val model = GallerySelectionModel()
        model.updateDataset(listOf(photo(1), photo(2))) { if (it.uri.endsWith("1")) "May" else "June" }
        model.toggle("media:1")
        assertEquals(1, model.summary.value.selectedCount)
        assertEquals(1024L, model.summary.value.selectedBytes)
        assertEquals(1, model.groupState("May").value.selectedCount)

        model.updateDataset(listOf(photo(2))) { "June" }
        assertEquals(0, model.summary.value.selectedCount)
        assertEquals(1, model.summary.value.totalCount)
    }

    @Test fun individualToggleCanSelectAndThenDeselectItem() = runBlocking {
        val model = GallerySelectionModel()
        model.updateDataset(listOf(photo(1), photo(2))) { "May" }
        model.toggle("media:1")
        assertEquals(1, model.summary.value.selectedCount)
        assertTrue(model.itemState("media:1").value)
        assertEquals(1024L, model.summary.value.selectedBytes)

        // Toggle again to deselect
        model.toggle("media:1")
        assertEquals(0, model.summary.value.selectedCount)
        assertFalse(model.itemState("media:1").value)
        assertEquals(0L, model.summary.value.selectedBytes)
        assertEquals(0, model.groupState("May").value.selectedCount)
    }

    @Test fun dragStyleSelectIsIdempotentAndKeepsAggregates() = runBlocking {
        val model = GallerySelectionModel()
        model.updateDataset(listOf(photo(1), photo(2))) { "May" }

        model.selectKey("media:1")
        model.selectKey("media:1")

        assertEquals(1, model.summary.value.selectedCount)
        assertEquals(1024L, model.summary.value.selectedBytes)
        assertTrue(model.itemState("media:1").value)
        assertEquals(1, model.groupState("May").value.selectedCount)
    }

    @Test fun updateMediaAndSelectAppliesEligibleGalleryKeysAtomically() = runBlocking {
        val model = GallerySelectionModel()
        val first = photo(1)
        val second = photo(2)
        val items = listOf(
            GallerySelectable("cloud-merged:1", first.size, first.createdAt, deviceUri = first.uri),
            GallerySelectable("cloud-merged:2", second.size, second.createdAt, deviceUri = second.uri),
        )

        model.updateMediaAndSelect(items, mapOf(first.uri to first, second.uri to second), listOf("cloud-merged:2")) { "May" }

        assertEquals(1, model.summary.value.selectedCount)
        assertEquals(second.size, model.summary.value.selectedBytes)
        assertFalse(model.itemState("cloud-merged:1").value)
        assertTrue(model.itemState("cloud-merged:2").value)
        assertEquals(listOf(second), model.selectedPhotos())
    }
}
