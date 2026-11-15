package com.allen.televault

import com.allen.televault.data.people.*
import com.allen.televault.domain.model.DevicePhoto
import org.junit.Assert.*
import org.junit.Test

class PeopleScanPlannerTest {
    @Test fun yieldingToUploadsDoesNotSpinAnotherEmptyBatch() {
        val batch = PeopleScanPlanner.next((0..100).map(::photo), emptyMap(), { true })
        assertTrue(batch.more)
        assertFalse(batch.continueAfter(0))
        assertTrue(batch.continueAfter(1))
        assertFalse(batch.copy(more = false).continueAfter(24))
    }
    private fun photo(id: Int) = PeoplePhotoSource(DevicePhoto("content://media/$id", "$id.jpg", "image/jpeg", id.toLong(), 100, 2), null)

    @Test fun largeImportsDrainCompletelyAndThenOnlyNewImagesAreScheduled() {
        val sources = (0..1100).map(::photo)
        val scanned = mutableMapOf<String, String>()
        val visits = mutableMapOf<String, Int>()
        do {
            val batch = PeopleScanPlanner.next(sources, scanned, { true })
            assertTrue(batch.sources.size <= 24)
            for (source in batch.sources) {
                visits[source.key] = (visits[source.key] ?: 0) + 1
                scanned[source.key] = source.signature // Also committed for a photo with no faces.
            }
        } while (batch.more)
        assertEquals(sources.size, visits.size)
        assertTrue(visits.values.all { it == 1 })
        assertTrue(PeopleScanPlanner.next(sources, scanned, { true }).sources.isEmpty())
        assertEquals(listOf(photo(1101)), PeopleScanPlanner.next(sources + photo(1101), scanned, { true }).sources)
    }

    @Test fun unchangedZeroFaceImagesAndDuplicatesStayCompleteButChangedBytesCanBeReprocessed() {
        val original = photo(1)
        val scanned = mapOf(original.key to original.signature)
        assertTrue(PeopleScanPlanner.next(listOf(original, original), scanned, { true }).sources.isEmpty())
        val changed = original.copy(device = original.device!!.copy(modifiedAt = 3))
        assertEquals(listOf(changed), PeopleScanPlanner.next(listOf(changed), scanned, { true }).sources)
    }

    @Test fun unreadableImagesBackOffWithoutStarvingTheRestOfTheImport() {
        val sources = (0..100).map(::photo)
        val batch = PeopleScanPlanner.next(sources, emptyMap(), { it.key != photo(0).key })
        assertFalse(batch.sources.any { it.key == photo(0).key })
        assertEquals(101, batch.pending)
        assertTrue(batch.more)
        assertEquals(24, batch.sources.size)
    }
}
