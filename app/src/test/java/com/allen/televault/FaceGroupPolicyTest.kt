package com.allen.televault

import com.allen.televault.domain.people.*
import org.junit.Assert.*
import org.junit.Test

class FaceGroupPolicyTest {
    private fun vector(x: Float, y: Float) = FaceMath.normalized(FloatArray(128).apply { this[0] = x; this[1] = y })
    private fun group(id: String, x: Float, y: Float, name: String = "") = FaceGroupEvidence(id, name, listOf(vector(x, y)))

    @Test fun obviousDuplicatesMergeInsteadOfBecomingReviewQuestions() {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .99f, .01f)), emptySet())
        assertNotNull(decision.merge)
        assertNull(decision.review)
    }
    @Test fun borderlinePairsGetReviewButClearNegativesDoNot() {
        assertNotNull(FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .42f, .9075f)), emptySet()).review)
        assertEquals(FaceGroupDecision(), FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .2f, .98f)), emptySet()))
    }
    @Test fun equallySimilarCompetingIdentitiesStayAmbiguous() {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .6f, .8f), group("c", .6f, -.8f)), emptySet())
        assertNull(decision.merge)
        assertNotNull(decision.review)
    }
    @Test fun aStrongConsistentDuplicateCliqueCanMergeDespiteTiedScores() {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .99f, .01f), group("c", .99f, -.01f)), emptySet())
        assertNotNull(decision.merge)
        assertNull(decision.review)
    }
    @Test fun similarityBridgesCannotCollapseConflictingNeighbors() {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .8f, .6f), group("c", .8f, -.6f)), emptySet())
        assertNull(decision.merge)
        assertNotNull(decision.review)
    }
    @Test fun previousNoAnswersAndCooccurrenceBlockBothMergesAndQuestions() {
        assertEquals(FaceGroupDecision(), FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", 1f, 0f)), setOf(PeoplePolicy.pair("a", "b"))))
    }
    @Test fun conflictingNamesNeedConfirmationButMatchingNamesCanConsolidate() {
        val a = group("a", 1f, 0f, "Alice")
        assertNull(FaceGroupPolicy.decide(listOf(a, group("b", 1f, 0f, "Bob")), emptySet()).merge)
        assertNotNull(FaceGroupPolicy.decide(listOf(a, group("b", 1f, 0f, " alice ")), emptySet()).merge)
    }
    @Test fun oneOutlierCannotMergeTwoOtherwiseDifferentGroups() {
        val x = vector(1f, 0f); val y = vector(0f, 1f); val opposite = vector(0f, -1f)
        val a = FaceGroupEvidence("a", "", listOf(x, y, y))
        val b = FaceGroupEvidence("b", "", listOf(x, opposite, opposite))
        assertEquals(FaceGroupDecision(), FaceGroupPolicy.decide(listOf(a, b), emptySet()))
    }
    @Test fun newPhotosUseTheTunedThresholdWhileKeepingRunnerUpProtection() {
        assertEquals("person", PeoplePolicy.match(vector(.46f, .888f), mapOf("person" to listOf(vector(1f, 0f))), emptySet()))
        assertNull(PeoplePolicy.match(vector(.43f, .903f), mapOf("person" to listOf(vector(1f, 0f))), emptySet()))
    }

    @Test fun batchedComparisonsCanFindDuplicatesOutsideTheOldTwoHundredGroupPrefix() {
        val ids = (0..250).map { "person-%04d".format(it) }
        val visited = mutableSetOf<String>()
        var cursor = ""
        do {
            val window = PeoplePolicy.groupWindow(ids, cursor)
            visited += window
            cursor = if (window.last() == ids.last()) "" else window.last()
        } while (cursor.isNotEmpty())
        assertEquals(ids.toSet(), visited)
        val groups = listOf(group("early", 1f, 0f), group("late", .99f, .01f))
        assertNotNull(FaceGroupPolicy.decide(groups, emptySet(), setOf("late")).merge)
    }

    @Test fun aCompetitorOutsideTheAnchorBatchStillPreventsAnAmbiguousMerge() {
        val groups = listOf(group("a", 1f, 0f), group("b", .6f, .8f), group("outside", .6f, -.8f))
        val result = FaceGroupPolicy.decide(groups, emptySet(), setOf("a"))
        assertNull(result.merge)
        assertNotNull(result.review)
    }

    @Test fun samplingRetainsALearnedSidePoseInsteadOfOnlyRepeatedFrontViews() {
        val front = vector(1f, 0f); val side = vector(0f, 1f)
        val samples = List(20) { front } + side
        val selected = PeoplePolicy.diverseSamples(samples)
        assertEquals(6, selected.size)
        assertTrue(20 in selected)
    }

    @Test fun deferringAQuestionDoesNotPermanentlyBlockAConfidentFutureMerge() {
        val pair = setOf(PeoplePolicy.pair("a", "b"))
        val uncertain = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .42f, .9075f)), emptySet(), reviewBlocked = pair)
        assertNull(uncertain.review)
        val clear = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", 1f, 0f)), emptySet(), reviewBlocked = pair)
        assertNotNull(clear.merge)
    }
}
