package com.allen.televault

import com.allen.televault.domain.people.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FaceGroupPolicyTest {
    private fun vector(x: Float, y: Float) = FaceMath.normalized(FloatArray(128).apply { this[0] = x; this[1] = y })
    private fun group(id: String, x: Float, y: Float, name: String = "") = FaceGroupEvidence(id, name, listOf(vector(x, y)))

    @Test fun comparisonSuspendsAndResumesWithoutChangingItsDecision() = runBlocking {
        val groups = listOf(group("a", 1f, 0f), group("b", .99f, .01f), group("c", 0f, 1f))
        val expected = FaceGroupPolicy.decide(groups, emptySet())
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val work = async(start = CoroutineStart.UNDISPATCHED) {
            FaceGroupPolicy.decide(groups, emptySet(), checkpoint = { reached.complete(Unit); resume.await() })
        }
        reached.await()
        assertFalse(work.isCompleted)
        resume.complete(Unit)
        assertEquals(expected, work.await())
    }

    @Test fun cancelledComparisonDoesNotReportAnUnfinishedAnchor() = runBlocking {
        val anchors = mutableListOf<String>()
        val reached = CompletableDeferred<Unit>()
        val work = launch(start = CoroutineStart.UNDISPATCHED) {
            FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .99f, .01f)), emptySet(),
                onAnchorScored = { anchors += it }, checkpoint = { reached.complete(Unit); awaitCancellation() })
        }
        reached.await()
        work.cancelAndJoin()
        assertTrue(anchors.isEmpty())
    }

    private fun overlappingPoseGroups(samePhoto: Boolean = false): List<FaceGroupEvidence> {
        fun feature(axis: Int, strength: Float, noise: Int) = FaceMath.normalized(FloatArray(128).apply {
            this[axis] = strength; this[noise] = kotlin.math.sqrt(1f - strength * strength)
        })
        val media = if (samePhoto) listOf("one-photo", "one-photo") else listOf("one", "two")
        return listOf(
            FaceGroupEvidence("a", "Alice", listOf(plane(0), plane(1)), media),
            FaceGroupEvidence("b", "", listOf(feature(0, .84f, 2), feature(1, .71f, 3)), media),
            FaceGroupEvidence("c", "", listOf(feature(0, .73f, 4), feature(1, .73f, 5)), media),
        )
    }

    @Test fun separatePhotosCorroboratePoseOverlapDespiteModerateGroupCompetitors() = runBlocking {
        val groups = overlappingPoseGroups()
        val decision = FaceGroupPolicy.decide(groups, emptySet())
        assertEquals("a:b", decision.merge?.let { PeoplePolicy.pair(it.a, it.b) })
        assertEquals(.71f, requireNotNull(decision.merge).corroboratedScore, .001f)
        assertNull(decision.review)
        assertFalse(FaceGroupPolicy.decide(groups, setOf("a:b")).merges.any { PeoplePolicy.pair(it.a, it.b) == "a:b" })
        assertFalse(FaceGroupPolicy.decide(groups.map { if (it.id == "b") it.copy(name = "Bob") else it }, emptySet()).merges.any { PeoplePolicy.pair(it.a, it.b) == "a:b" })
    }

    @Test fun repeatedCropsOfOnePhotoDoNotCountAsIndependentOverlap() = runBlocking {
        val cache = FaceGroupScoreCache()
        val original = overlappingPoseGroups()
        assertNotNull(FaceGroupPolicy.decide(original, emptySet(), scoreCache = cache).merge)
        val repeated = original.map { it.copy(mediaKeys = listOf("same-photo", "same-photo")) }
        assertNull(FaceGroupPolicy.decide(repeated, emptySet(), scoreCache = cache).merge)
    }

    @Test fun aSingleSharedPoseCannotUseTheCorroboratedOverlapShortcut() = runBlocking {
        val original = overlappingPoseGroups()
        val changed = original.map { if (it.id == "b") it.copy(vectors = listOf(it.vectors[0], plane(1, .5f, .866f))) else it }
        assertNull(FaceGroupPolicy.decide(changed, emptySet(), anchors = setOf("b")).merge)
    }

    @Test fun weakIsolatedQuestionsAreSuppressedButStrongPoseOverlapStillGetsReview() = runBlocking {
        assertNull(FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .42f, .9075f)), emptySet()).review)
        val a = FaceGroupEvidence("a", "", listOf(plane(0), plane(2)))
        val b = FaceGroupEvidence("b", "", listOf(plane(0, .85f, .5268f), plane(2, .42f, .9075f)))
        val result = FaceGroupPolicy.decide(listOf(a, b), emptySet())
        assertNull(result.merge)
        assertNotNull(result.review)
    }

    @Test fun betterMatchesOutsideTheWindowPreventAnInferiorQuestionAndInvalidatePendingOnes() = runBlocking {
        val groups = listOf(group("a", 1f, 0f), group("b", .52f, .8542f),
            FaceGroupEvidence("c", "", listOf(FaceMath.normalized(FloatArray(128).apply { this[0] = .8f; this[2] = .6f }))))
        val result = FaceGroupPolicy.decide(groups, emptySet(), anchors = setOf("b"), allowAutomaticMerge = false, pendingGroups = "a" to "b")
        assertNull(result.review)
        assertEquals("a:c", FaceGroupPolicy.decide(groups, emptySet(), allowAutomaticMerge = false).review?.let { PeoplePolicy.pair(it.a, it.b) })
    }

    @Test fun mutuallyConsistentPoseVariantsMergeWithoutAskingAboutEveryDuplicate() = runBlocking {
        val groups = (1..3).map { index -> FaceGroupEvidence("pose-$index", "", listOf(
            FaceMath.normalized(FloatArray(128).apply { this[0] = .8f; this[index] = .6f })
        )) }
        assertEquals(.64f, FaceMath.cosine(groups[0].vectors[0], groups[1].vectors[0]), .001f)
        assertNotNull(FaceGroupPolicy.decide(groups, emptySet()).merge)
        assertNull(FaceGroupPolicy.decide(groups, emptySet()).review)
        val blocked = setOf(PeoplePolicy.pair("pose-2", "pose-3"))
        assertNull(FaceGroupPolicy.decide(groups, blocked, anchors = setOf("pose-1")).merge)
    }

    @Test fun aClearerPoseMatchDoesNotNeedTheOldEightPointLead() = runBlocking {
        fun feature(x: Float, axis: Int) = FaceMath.normalized(FloatArray(128).apply {
            this[0] = x; this[axis] = kotlin.math.sqrt(1f - x * x)
        })
        val groups = listOf(group("a", 1f, 0f), FaceGroupEvidence("b", "", listOf(feature(.62f, 1))),
            FaceGroupEvidence("c", "", listOf(feature(.56f, 2))))
        assertEquals(setOf("a", "b"), FaceGroupPolicy.decide(groups, emptySet()).merge?.let { setOf(it.a, it.b) })
    }

    @Test fun moreThan32ConsistentDuplicateGroupsCanConsolidate() = runBlocking {
        val groups = (0 until 48).map { group("duplicate-%02d".format(it), 1f, .001f * it) }
        val decision = FaceGroupPolicy.decide(groups, emptySet(), anchors = groups.take(8).map { it.id }.toSet(), maxMerges = 16)
        assertTrue(decision.merges.isNotEmpty())
        assertNull(decision.review)
        val blocked = groups.drop(1).map { PeoplePolicy.pair(groups.first().id, it.id) }.toSet()
        assertTrue(FaceGroupPolicy.decide(groups, blocked, anchors = setOf(groups.first().id)).merges.isEmpty())
    }

    @Test fun largeNeighborhoodStillChecksConflictsOutsideTheWindow() = runBlocking {
        val groups = (0 until 40).map { group("duplicate-%02d".format(it), 1f, .001f * it) }
        val blocked = setOf(PeoplePolicy.pair(groups[38].id, groups[39].id))
        assertNull(FaceGroupPolicy.decide(groups, blocked, anchors = setOf(groups.first().id)).merge)
        assertNull(FaceGroupPolicy.decide(groups.mapIndexed { i, g -> g.copy(name = if (i == 39) "Bob" else "Alice") },
            emptySet(), anchors = setOf(groups.first().id)).merge)
    }

    @Test fun ambiguousWeakMatchesDoNotExpandAWindowToTheWholeQuadraticIndex() = runBlocking {
        // Distinct groups all share a moderate component: none has a clear winner.
        val groups = (0 until 100).map { index -> FaceGroupEvidence("person-$index", "", listOf(
            FaceMath.normalized(FloatArray(128).apply { this[0] = .75f; this[index + 1] = .66f })
        )) }
        var comparisons = 0
        val result = FaceGroupPolicy.decide(groups, emptySet(), anchors = setOf(groups.first().id), checkpoint = { comparisons++ })
        assertNull(result.merge)
        assertNotNull(result.review)
        assertTrue("Only anchor edges and early ambiguity witnesses should be checked: $comparisons", comparisons < 500)
    }

    @Test fun independentClearPairsMergeTogetherWithoutReusingAnIdentity() = runBlocking {
        val groups = listOf(group("a", 1f, 0f), group("b", .999f, .001f),
            group("c", 0f, 1f), group("d", .001f, .999f))
        val result = FaceGroupPolicy.decide(groups, emptySet(), maxMerges = 16)
        assertEquals(setOf("a:b", "c:d"), result.merges.map { PeoplePolicy.pair(it.a, it.b) }.toSet())
        assertEquals(4, result.merges.flatMap { listOf(it.a, it.b) }.toSet().size)
        assertNull(result.review)
        assertEquals(1, FaceGroupPolicy.decide(groups, emptySet()).merges.size)
    }

    @Test fun batchedMergesStillRespectNegativesNamesAndGlobalCompetitors() = runBlocking {
        val groups = listOf(group("a", 1f, 0f, "Alice"), group("b", .999f, .001f, "Bob"),
            group("c", 0f, 1f), group("d", .001f, .999f))
        val result = FaceGroupPolicy.decide(groups, setOf(PeoplePolicy.pair("c", "d")), maxMerges = 16)
        assertTrue(result.merges.isEmpty())
        val bridge = listOf(group("a", 1f, 0f), group("b", .8f, .6f), group("c", .8f, -.6f))
        assertTrue(FaceGroupPolicy.decide(bridge, emptySet(), anchors = setOf("a"), maxMerges = 16).merges.isEmpty())
    }

    @Test fun unchangedVectorSelectionsReuseScoresAndTheCacheIsBounded() = runBlocking {
        val cache = FaceGroupScoreCache(1)
        val a = group("a", 1f, 0f); val b = group("b", 1f, 0f); val c = group("c", 0f, 1f)
        var computed = 0
        fun score(first: FaceGroupEvidence, second: FaceGroupEvidence) = cache.score(first, second) {
            computed++
            FaceGroupLink(first.id, second.id, 1f, 0, 0, 1f)
        }
        score(a, b); score(a.copy(name = "Alice"), b.copy(vectors = b.vectors.toList()))
        assertEquals(1, computed)
        score(a, c); score(a, b)
        assertEquals(3, computed) // The oldest entry was evicted.
        cache.clear(); score(a, b)
        assertEquals(4, computed)
    }

    @Test fun cachedScoresCannotBypassChangedFeaturesNamesOrNewNegativeAnswers() = runBlocking {
        val cache = FaceGroupScoreCache(2)
        val original = listOf(group("a", 1f, 0f), group("b", .999f, .001f))
        assertNotNull(FaceGroupPolicy.decide(original, emptySet(), scoreCache = cache).merge)
        assertNull(FaceGroupPolicy.decide(original, setOf(PeoplePolicy.pair("a", "b")), scoreCache = cache).merge)
        assertNull(FaceGroupPolicy.decide(listOf(original[0].copy(name = "Alice"), original[1].copy(name = "Bob")),
            emptySet(), scoreCache = cache).merge)
        assertNull(FaceGroupPolicy.decide(listOf(original[0], group("b", 0f, 1f)), emptySet(), scoreCache = cache).merge)
        assertNotNull(FaceGroupPolicy.decide(original, emptySet(), scoreCache = cache).merge)
        val anchors = mutableListOf<String>()
        FaceGroupPolicy.decide(original, emptySet(), onAnchorScored = { anchors += it })
        assertEquals(listOf("a", "b"), anchors)
    }

    @Test fun obviousDuplicatesMergeInsteadOfBecomingReviewQuestions() = runBlocking {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .99f, .01f)), emptySet())
        assertNotNull(decision.merge)
        assertNull(decision.review)
    }
    @Test fun borderlinePairsGetReviewButClearNegativesDoNot() = runBlocking {
        assertNull(FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .42f, .9075f)), emptySet()).review)
        assertNotNull(FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .52f, .8542f)), emptySet(), allowAutomaticMerge = false).review)
        assertEquals(FaceGroupDecision(), FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .2f, .98f)), emptySet()))
    }
    @Test fun equallySimilarCompetingIdentitiesStayAmbiguous() = runBlocking {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .6f, .8f), group("c", .6f, -.8f)), emptySet())
        assertNull(decision.merge)
        assertNotNull(decision.review)
    }
    @Test fun aStrongConsistentDuplicateCliqueCanMergeDespiteTiedScores() = runBlocking {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .99f, .01f), group("c", .99f, -.01f)), emptySet())
        assertNotNull(decision.merge)
        assertNull(decision.review)
    }
    @Test fun similarityBridgesCannotCollapseConflictingNeighbors() = runBlocking {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .8f, .6f), group("c", .8f, -.6f)), emptySet())
        assertNull(decision.merge)
        assertNotNull(decision.review)
    }
    @Test fun previousNoAnswersAndCooccurrenceBlockBothMergesAndQuestions() = runBlocking {
        assertEquals(FaceGroupDecision(), FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", 1f, 0f)), setOf(PeoplePolicy.pair("a", "b"))))
    }
    @Test fun conflictingNamesNeedConfirmationButMatchingNamesCanConsolidate() = runBlocking {
        val a = group("a", 1f, 0f, "Alice")
        assertNull(FaceGroupPolicy.decide(listOf(a, group("b", 1f, 0f, "Bob")), emptySet()).merge)
        assertNotNull(FaceGroupPolicy.decide(listOf(a, group("b", 1f, 0f, " alice ")), emptySet()).merge)
    }
    @Test fun oneOutlierCannotMergeTwoOtherwiseDifferentGroups() = runBlocking {
        val x = vector(1f, 0f); val y = vector(0f, 1f); val opposite = vector(0f, -1f)
        val a = FaceGroupEvidence("a", "", listOf(x, y, y))
        val b = FaceGroupEvidence("b", "", listOf(x, opposite, opposite))
        assertEquals(FaceGroupDecision(), FaceGroupPolicy.decide(listOf(a, b), emptySet()))
    }
    @Test fun newPhotosUseTheTunedThresholdWhileKeepingRunnerUpProtection() = runBlocking {
        assertEquals("person", PeoplePolicy.match(vector(.46f, .888f), mapOf("person" to listOf(vector(1f, 0f))), emptySet()))
        assertNull(PeoplePolicy.match(vector(.43f, .903f), mapOf("person" to listOf(vector(1f, 0f))), emptySet()))
    }

    @Test fun batchedComparisonsCanFindDuplicatesOutsideTheOldTwoHundredGroupPrefix() = runBlocking {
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

    @Test fun aCompetitorOutsideTheAnchorBatchStillPreventsAnAmbiguousMerge() = runBlocking {
        val groups = listOf(group("a", 1f, 0f), group("b", .6f, .8f), group("outside", .6f, -.8f))
        val result = FaceGroupPolicy.decide(groups, emptySet(), setOf("a"))
        assertNull(result.merge)
        assertNotNull(result.review)
    }

    @Test fun samplingRetainsALearnedSidePoseInsteadOfOnlyRepeatedFrontViews() = runBlocking {
        val front = vector(1f, 0f); val side = vector(0f, 1f)
        val samples = List(20) { front } + side
        val selected = PeoplePolicy.diverseSamples(samples)
        assertEquals(6, selected.size)
        assertTrue(20 in selected)
    }

    @Test fun deferringAQuestionDoesNotPermanentlyBlockAConfidentFutureMerge() = runBlocking {
        val pair = setOf(PeoplePolicy.pair("a", "b"))
        val uncertain = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", .42f, .9075f)), emptySet(), reviewBlocked = pair)
        assertNull(uncertain.review)
        val clear = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", 1f, 0f)), emptySet(), reviewBlocked = pair)
        assertNotNull(clear.merge)
    }

    @Test fun pausedAutomaticMergingStillAllowsExplicitReview() = runBlocking {
        val decision = FaceGroupPolicy.decide(listOf(group("a", 1f, 0f), group("b", 1f, 0f)), emptySet(), allowAutomaticMerge = false)
        assertNull(decision.merge)
        assertNotNull(decision.review)
    }

    @Test fun anUnavailablePhotoCannotHideAReviewablePair() = runBlocking {
        val groups = listOf(group("a", 1f, 0f), group("b", .52f, .8542f), group("unavailable", .55f, -.835f))
        val decision = FaceGroupPolicy.decide(groups, emptySet(), allowAutomaticMerge = false, reviewGroups = setOf("a", "b"))
        assertEquals(setOf("a", "b"), decision.review?.let { setOf(it.a, it.b) })
    }

    @Test fun aLongPrefixOfConflictingNamesDoesNotHideOtherClearDuplicates() = runBlocking {
        val groups = (0..12).map { group("named-$it", 1f, 0f, "Person $it") } +
            listOf(group("other-a", 0f, 1f), group("other-b", .02f, .9998f))
        val decision = FaceGroupPolicy.decide(groups, emptySet())
        assertEquals(setOf("other-a", "other-b"), decision.merge?.let { setOf(it.a, it.b) })
    }

    private fun plane(axis: Int, x: Float = 1f, y: Float = 0f) = FaceMath.normalized(FloatArray(128).apply {
        this[axis] = x; this[axis + 1] = y
    })

    @Test fun anIndependentQuestionCanBeOfferedWhileClearGroupsMerge() = runBlocking {
        val groups = listOf(
            FaceGroupEvidence("clear-a", "Alice", listOf(plane(0))),
            FaceGroupEvidence("clear-b", "", listOf(plane(0, .99f, .01f))),
            FaceGroupEvidence("question-a", "Alice", listOf(plane(2))),
            FaceGroupEvidence("question-b", "Bob", listOf(plane(2, .52f, .8542f))),
        )
        val decision = FaceGroupPolicy.decide(groups, emptySet())
        assertEquals(setOf("clear-a", "clear-b"), decision.merge?.let { setOf(it.a, it.b) })
        assertEquals(setOf("question-a", "question-b"), decision.review?.let { setOf(it.a, it.b) })
    }

    @Test fun otherConfidentPairsAreMergedRatherThanAskedAsQuestions() = runBlocking {
        val groups = listOf(
            FaceGroupEvidence("a", "", listOf(plane(0))), FaceGroupEvidence("b", "", listOf(plane(0, .99f, .01f))),
            FaceGroupEvidence("c", "", listOf(plane(2))), FaceGroupEvidence("d", "", listOf(plane(2, .99f, .01f))),
        )
        val decision = FaceGroupPolicy.decide(groups, emptySet())
        assertNotNull(decision.merge)
        assertNull(decision.review)
    }

    @Test fun corroboratedNearIdenticalFacesOutrankWeakerPoseCompetitors() = runBlocking {
        fun three(x: Float, y: Float, z: Float) = FaceMath.normalized(FloatArray(128).apply {
            this[0] = x; this[1] = y; this[2] = z
        })
        val groups = listOf(
            FaceGroupEvidence("a", "Alice", listOf(three(1f, 0f, 0f), three(0f, 1f, 0f))),
            FaceGroupEvidence("b", "", listOf(three(1f, 0f, 0f), three(.3f, .5f, kotlin.math.sqrt(.66f)))),
            FaceGroupEvidence("c", "", listOf(three(.65f, .65f, -kotlin.math.sqrt(.155f))))
        )
        val decision = FaceGroupPolicy.decide(groups, emptySet())
        assertEquals(setOf("a", "b"), decision.merge?.let { setOf(it.a, it.b) })
        assertNull(decision.review)
        // An old question outside this batch must not keep asking about an automatic match.
        val later = FaceGroupPolicy.decide(groups, emptySet(), anchors = setOf("c"), pendingGroups = "a" to "b")
        assertEquals(setOf("a", "c"), later.review?.let { setOf(it.a, it.b) })
    }

    @Test fun aNearIdenticalOutlierStillNeedsCorroboration() = runBlocking {
        val a = FaceGroupEvidence("a", "", listOf(plane(0), plane(2)))
        val b = FaceGroupEvidence("b", "", listOf(plane(0), plane(2, .42f, .9075f)))
        val decision = FaceGroupPolicy.decide(listOf(a, b), emptySet())
        assertNull(decision.merge)
        val question = requireNotNull(decision.review)
        assertEquals(.42f, FaceMath.cosine(a.vectors[question.firstSample], b.vectors[question.secondSample]), .001f)
        assertEquals(question.score, FaceMath.cosine(a.vectors[question.firstSample], b.vectors[question.secondSample]), .001f)
        assertEquals(1f, question.peakScore, .001f)
    }

    @Test fun aSavedUncertainQuestionIsRevalidatedOutsideTheCurrentWindow() = runBlocking {
        val groups = listOf(group("a", 1f, 0f, "Alice"), group("b", .52f, .8542f, "Bob"), group("c", 0f, -1f))
        val decision = FaceGroupPolicy.decide(groups, emptySet(), anchors = setOf("c"), pendingGroups = "a" to "b")
        assertEquals(setOf("a", "b"), decision.review?.let { setOf(it.a, it.b) })
        assertNull(FaceGroupPolicy.decide(groups, setOf(PeoplePolicy.pair("a", "b")),
            anchors = setOf("c"), pendingGroups = "a" to "b").review)
    }
}
