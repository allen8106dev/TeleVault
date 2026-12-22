package com.allen.televault

import com.allen.televault.data.people.*
import com.allen.televault.domain.model.DevicePhoto
import org.junit.Assert.*
import org.junit.Test
import com.allen.televault.domain.people.PeoplePolicy
import kotlin.random.Random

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

    @Test fun boundedSelectionKeepsTheSamePriorityOrderAndPendingCounts() {
        val random = Random(421)
        repeat(30) {
            val shuffled = (0..250).map(::photo).shuffled(random)
            val sources = shuffled + shuffled.take(10)
            val scans = shuffled.filter { random.nextBoolean() }.associate { source ->
                source.key to if (random.nextBoolean()) source.signature else "old-signature"
            }
            val blocked = shuffled.filter { random.nextInt(5) == 0 }.map { it.key }.toSet()
            val pending = sources.distinctBy { it.key }.filter { scans[it.key] != it.signature }
            val ready = pending.filter { it.key !in blocked }.sortedWith(compareBy<com.allen.televault.data.people.PeoplePhotoSource> {
                PeoplePolicy.priority(scans[it.key], it.signature)
            }.thenBy { it.device?.createdAt ?: it.cloud?.createdAt ?: 0L }.thenBy { it.key })
            val batch = PeopleScanPlanner.next(sources, scans, { it.key !in blocked }, limit = 17)
            assertEquals(ready.take(17), batch.sources)
            assertEquals(pending.size, batch.pending)
            assertEquals(ready.size > 17, batch.more)
        }
    }
}
