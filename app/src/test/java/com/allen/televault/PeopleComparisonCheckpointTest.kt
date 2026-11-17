package com.allen.televault

import com.allen.televault.data.people.PeopleComparisonCheckpoint
import org.junit.Assert.*
import org.junit.Test

class PeopleComparisonCheckpointTest {
    @Test fun interruptionKeepsTheCursorCountersAndPass() {
        val saved = PeopleComparisonCheckpoint(pass = 3).record(listOf("a", "b", "c"), listOf("a", "b"), "b", 2, false, "before")
        val restored = PeopleComparisonCheckpoint.parse(saved.encode()).resume("changed-by-new-photo")
        assertEquals(saved.copy(passMerged = true), restored)
    }
    @Test fun completedUnchangedPassIsReusedAndChangedEvidenceStartsNextPass() {
        val saved = PeopleComparisonCheckpoint().record(listOf("a"), listOf("a"), "", 0, true, "same")
        assertEquals(saved, saved.resume("same"))
        val next = saved.resume("changed")
        assertEquals(2, next.pass)
        assertFalse(next.complete)
        assertTrue(next.checked.isEmpty())
    }
    @Test fun aPassWithMergesMustRevisitEarlierGroupsEvenWithoutNewPhotos() {
        val saved = PeopleComparisonCheckpoint().record(listOf("a"), listOf("a"), "", 4, true, "same")
        val next = PeopleComparisonCheckpoint.parse(saved.encode()).resume("same")
        assertEquals(2, next.pass)
        assertEquals(4, next.merged)
        assertFalse(next.passMerged)
        assertFalse(next.complete)
    }
    @Test fun removedGroupsCannotInflateProgressAndMalformedStateRestartsSafely() {
        val saved = PeopleComparisonCheckpoint(checked = setOf("removed", "a"))
            .record(listOf("a", "b"), listOf("b"), "", 0, true, "new")
        assertEquals(setOf("a", "b"), saved.checked)
        assertEquals(PeopleComparisonCheckpoint(), PeopleComparisonCheckpoint.parse("broken"))
    }
}
