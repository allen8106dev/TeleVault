package com.allen.televault

import com.allen.televault.data.people.*
import com.allen.televault.domain.people.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PeopleComparisonQueueTest {
    private fun settled(versions: Map<String, String>, graph: Map<String, Set<String>> = versions.mapValues { emptySet() }) =
        PeopleComparisonQueue().resume(versions, "policy").let { it.record(it.pending, graph, 0) }

    @Test fun unrelatedNewGroupDoesNotRequeueTheWholeLibrary() {
        val versions = (0 until 100).associate { "person-$it" to "same-$it" }
        val next = settled(versions).resume(versions + ("new" to "feature"), "policy")
        assertEquals(listOf("new"), next.pending)
        assertEquals(100, next.checked.size)
    }

    @Test fun interruptionRoundTripsPendingOrderAndRecordedMerges() {
        val queue = PeopleComparisonQueue().resume(mapOf("a" to "1", "b" to "1", "c" to "1"), "policy")
            .record(listOf("a"), mapOf("a" to emptySet()), 2)
        assertEquals(queue, PeopleComparisonQueue.parse(queue.encode()))
        assertEquals(listOf("b", "c"), queue.pending)
        assertEquals(2, queue.merged)
    }

    @Test fun reviewCandidatesSurviveCompletedWindowsAndRemoveOnlyTheAnsweredPair() {
        val queue = PeopleComparisonQueue().resume(mapOf("a" to "1", "b" to "1", "c" to "1", "d" to "1"), "policy")
            .record(listOf("a", "b", "c", "d"), mapOf("a" to setOf("b"), "b" to setOf("a"),
                "c" to setOf("d"), "d" to setOf("c")), 0)
        assertTrue(queue.complete)
        assertEquals(setOf("a" to "b", "c" to "d"), PeopleComparisonQueue.parse(queue.encode()).reviewPairs)
        assertEquals(setOf("c" to "d"), queue.removeReviewPair("a", "b").reviewPairs)
    }

    @Test fun changedOrDeletedCompetitorRequeuesItsPreviousNeighbors() {
        val versions = mapOf("a" to "1", "b" to "1", "c" to "1", "unrelated" to "1")
        val graph = mapOf("a" to setOf("b", "c"), "b" to setOf("a"), "c" to setOf("a"), "unrelated" to emptySet())
        val initial = settled(versions, graph)
        assertEquals(setOf("a", "b", "c"), initial.resume(versions + ("a" to "2"), "policy").pending.toSet())
        assertEquals(setOf("b", "c"), initial.resume(versions - "a", "policy").pending.toSet())
    }

    @Test fun newlyDiscoveredNeighborIsRevisitedEvenIfItWasPreviouslySettled() {
        val original = mapOf("a" to "1", "b" to "1", "unrelated" to "1")
        val changed = settled(original).resume(original + ("a" to "2"), "policy")
        val next = changed.record(listOf("a"), mapOf("a" to setOf("b")), 0)
        assertEquals(listOf("b"), next.pending)
        assertFalse("b" in next.checked)
        assertEquals(setOf("a", "b", "unrelated"), next.record(listOf("b"), mapOf("b" to setOf("a")), 0).checked)
    }

    @Test fun neighborAlreadyCheckedAgainstTheSameInputsIsNotRepeated() {
        val original = mapOf("a" to "1", "b" to "1")
        val next = settled(original).resume(original.mapValues { "2" }, "policy")
            .record(listOf("a"), mapOf("a" to setOf("b")), 0)
            .record(listOf("b"), mapOf("b" to setOf("a")), 0)
        assertTrue(next.complete)
        assertTrue(next.pending.isEmpty())
    }

    @Test fun mergingInvalidatesBothEndpointsWithoutResettingUnrelatedWork() {
        val initial = settled(mapOf("a" to "1", "b" to "1", "other" to "1"))
        val changed = initial.invalidate(setOf("a", "b"))
        assertEquals(setOf("a", "b"), changed.pending.toSet())
        assertEquals(setOf("other"), changed.checked)
        assertEquals(listOf("a"), changed.resume(mapOf("a" to "merged", "other" to "1"), "policy").pending)
    }

    @Test fun truncatedNeighborhoodsConservativelyRequeueAfterAnyChange() {
        val ids = (0 until 40).associate { "group-$it" to "1" }
        val graph = ids.mapValues { (id, _) -> if (id == "group-0") ids.keys - id else emptySet() }
        val initial = settled(ids, graph)
        assertTrue("group-0" in initial.crowded)
        assertEquals(PeopleComparisonQueue.NEIGHBORS_PER_GROUP, initial.neighbors.getValue("group-0").size)
        val restored = PeopleComparisonQueue.parse(initial.encode())
        assertTrue("group-0" in restored.resume(ids + ("unrelated-new" to "1"), "policy").pending)
        assertTrue(restored.resume(ids, "policy").complete)
    }

    @Test fun policyChangeRechecksEverythingButMigrationRetainsMergeCount() {
        val legacy = PeopleComparisonCheckpoint(pass = 4, merged = 33).encode()
        val migrated = PeopleComparisonQueue.parse(legacy).resume(mapOf("a" to "1"), "new-policy")
        assertEquals(33, migrated.merged)
        assertEquals(4, migrated.pass)
        assertEquals(listOf("a"), migrated.pending)
        val complete = migrated.record(listOf("a"), mapOf("a" to emptySet()), 0)
        assertEquals(listOf("a"), complete.resume(complete.versions, "changed-policy").pending)
        assertEquals(PeopleComparisonQueue(), PeopleComparisonQueue.parse("malformed"))
    }

    @Test fun incrementalDecisionsMatchFullRechecksAfterFeatureConstraintAndMembershipChanges() = runBlocking {
        val random = kotlin.random.Random(91)
        fun feature() = FaceMath.normalized(FloatArray(128).apply {
            this[0] = random.nextFloat(); this[1] = random.nextFloat(); this[2] = random.nextFloat() - .5f
        })
        val groups = (0 until 24).associate { "person-$it" to FaceGroupEvidence("person-$it", "", listOf(feature())) }.toMutableMap()
        val versions = groups.mapValues { "0" }.toMutableMap()
        val blocked = hashSetOf<String>()
        val decisions = mutableMapOf<String, FaceGroupDecision>()
        var queue = PeopleComparisonQueue()
        repeat(25) { step ->
            if (step > 0) {
                val id = groups.keys.sorted()[random.nextInt(groups.size)]
                when (step % 4) {
                    0 -> { groups.remove(id); versions.remove(id); decisions.remove(id) }
                    1 -> { groups[id] = groups.getValue(id).copy(vectors = listOf(feature())); versions[id] = "$step" }
                    2 -> {
                        val other = groups.keys.first { it != id }
                        val pair = PeoplePolicy.pair(id, other)
                        if (!blocked.add(pair)) blocked.remove(pair)
                        versions[id] = "$step"; versions[other] = "$step"
                    }
                    else -> {
                        val added = "new-$step"
                        groups[added] = FaceGroupEvidence(added, "", listOf(feature())); versions[added] = "$step"
                    }
                }
            }
            queue = PeopleComparisonQueue.parse(queue.encode()).resume(versions, "policy")
            var windows = 0
            while (!queue.complete) {
                check(windows++ < 100)
                val anchors = queue.pending.take(3)
                val observed = mutableMapOf<String, Set<String>>()
                for (id in anchors) decisions[id] = FaceGroupPolicy.decide(groups.values.toList(), blocked, anchors = setOf(id),
                    onNeighborsScored = { anchor, adjacent -> observed[anchor] = adjacent })
                queue = queue.record(anchors, observed, 0)
            }
            for (id in groups.keys) assertEquals("Decision for $id at update $step", FaceGroupPolicy.decide(groups.values.toList(), blocked,
                anchors = setOf(id)), decisions.getValue(id))
        }
    }
}
