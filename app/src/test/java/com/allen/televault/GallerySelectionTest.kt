package com.allen.televault

import com.allen.televault.data.local.GallerySelection
import org.junit.Assert.assertEquals
import org.junit.Test

class GallerySelectionTest {
    @Test fun deselectingTheLastItemExitsSelectionMode() {
        assertEquals(true, GallerySelection.shouldExitAfterDeselect(1))
        assertEquals(false, GallerySelection.shouldExitAfterDeselect(2))
    }

    @Test fun globalAndMonthSelectionsUseCompleteLightweightDatasets() {
        val all = (1..10_000).map { "media:$it" }
        val september = all.subList(1_000, 2_000)
        val october = all.subList(0, 1_000)
        val selected = GallerySelection.toggleGroup(emptySet(), september)
        assertEquals(1_000, selected.size)
        assertEquals(GallerySelection.State.ALL, GallerySelection.state(selected, september))
        assertEquals(GallerySelection.State.NONE, GallerySelection.state(selected, october))

        val bothMonths = GallerySelection.toggleGroup(selected, october)
        val septemberCleared = GallerySelection.toggleGroup(bothMonths, september)
        assertEquals(1_000, septemberCleared.size)
        assertEquals(GallerySelection.State.ALL, GallerySelection.state(septemberCleared, october))
        assertEquals(GallerySelection.State.PARTIAL, GallerySelection.state(bothMonths, all))
        assertEquals(GallerySelection.State.ALL, GallerySelection.state(GallerySelection.toggleGroup(bothMonths, all), all))
    }

    @Test fun togglingAnItemAndPruningMissingItemsPreservesOtherMonths() {
        val selected = setOf("oct:1", "sep:1", "sep:2")
        assertEquals(setOf("oct:1", "sep:2"), GallerySelection.toggle(selected, "sep:1"))
        assertEquals(setOf("oct:1", "sep:1"), GallerySelection.retainExisting(selected, setOf("oct:1", "sep:1")))
    }
}
