package com.allen.televault

import com.allen.televault.data.people.PeopleScanIndex
import com.allen.televault.domain.people.*
import org.junit.Assert.*
import org.junit.Test

class PeopleScanIndexTest {
    private fun face(id: String, person: String, media: String, axis: Int) = PeopleScanIndex.Face(id, person, media,
        FaceMath.normalized(FloatArray(128).apply { this[axis] = 1f }))

    @Test fun rescanAndCloudPromotionReplaceOnlyTheirSourcesAndRetainOtherAppearances() {
        val index = PeopleScanIndex()
        index.reset(7, listOf(face("old", "a", "photo", 0), face("alias", "a", "content://alias", 1),
            face("retained", "a", "other-photo", 2), face("unrelated", "b", "b-photo", 3)))
        val unrelated = index.groups().getValue("b")
        index.committed(7, "photo", "content://alias", listOf(face("new", "c", "photo", 4)))
        assertEquals(8L, index.revision)
        assertEquals(setOf("a", "b", "c"), index.groups().keys)
        assertEquals(1, index.groups().getValue("a").size)
        assertEquals("a", PeoplePolicy.match(face("q", "", "", 2).vector, index.groups(), emptySet()))
        assertNull(PeoplePolicy.match(face("q", "", "", 0).vector, index.groups(), emptySet()))
        assertSame(unrelated, index.groups().getValue("b"))
    }

    @Test fun externalMutationRequiresReloadAndCannotBeAssignedTheCurrentRevision() {
        val index = PeopleScanIndex()
        index.reset(4, listOf(face("a", "old-person", "one", 0)))
        index.committed(4, "two", null, listOf(face("b", "old-person", "two", 1)))
        assertNotEquals(6L, index.revision) // A separate merge advances the gate to 6.
        index.reset(6, listOf(face("a", "merged-person", "one", 0), face("b", "merged-person", "two", 1)))
        assertEquals(setOf("merged-person"), index.groups().keys)
        try { index.committed(5, "two", null, emptyList()); fail("Stale revision accepted") } catch (_: IllegalStateException) { }
        assertEquals(2, index.groups().getValue("merged-person").size)
    }

    @Test fun zeroFaceRescanRemovesEmptyGroupsAndNeverKeepsOldFeatures() {
        val index = PeopleScanIndex()
        index.reset(1, listOf(face("a", "person", "source", 0)))
        index.committed(1, "source", null, emptyList())
        assertTrue(index.groups().isEmpty())
        assertEquals(2L, index.revision)
    }

    @Test fun incrementalExactMatchingAgreesWithRebuildingEveryPhoto() {
        val index = PeopleScanIndex()
        var rows = (0 until 30).map { face("old-$it", "person-${it % 10}", "source-$it", it % 20) }
        index.reset(0, rows)
        repeat(25) { revision ->
            val source = "source-$revision"
            val addition = listOf(face("new-$revision", "new-person-${revision % 5}", source, revision % 20))
            index.committed(revision.toLong(), source, null, addition)
            rows = rows.filter { it.media != source } + addition
            val rebuilt = rows.groupBy { it.person }.mapValues { (_, faces) -> faces.map { it.vector } }
            for (axis in 0 until 24) {
                val query = face("query", "", "", axis).vector
                val excluded = setOf("person-0", "new-person-1")
                assertEquals(PeoplePolicy.match(query, rebuilt, excluded), PeoplePolicy.match(query, index.groups(), excluded))
            }
        }
    }
}
