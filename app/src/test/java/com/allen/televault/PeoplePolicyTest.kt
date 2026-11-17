package com.allen.televault

import com.allen.televault.domain.people.*
import org.junit.Assert.*
import org.junit.Test

class PeoplePolicyTest {
    private data class Person(val id: String, val name: String, val photos: Int)
    private fun vector(x: Float, y: Float) = FaceMath.normalized(FloatArray(128).apply { this[0] = x; this[1] = y })

    @Test fun unchangedGroupsReuseSelectionButChangedEvidenceInvalidatesIt() {
        val cache = FaceGroupSampleCache(2)
        val vectors = List(10) { vector(1f, it / 10f) }
        val first = cache.select("person", vectors)
        assertSame(first, cache.select("person", vectors.toList()))
        val changed = cache.select("person", vectors + vector(0f, 1f))
        assertNotSame(first, changed)
        assertTrue(10 in changed)
        cache.clear()
        assertNotSame(changed, cache.select("person", vectors + vector(0f, 1f)))
    }

    @Test fun namedFirstThenPhotoCountWithStableTies() {
        val people = listOf(Person("u", "", 100), Person("a", "Alice", 2), Person("z", "Zoe", 10),
            Person("w", "  ", 1), Person("b", "Bob", 2), Person("v", "", 20))
        assertEquals(listOf("z", "a", "b", "u", "v", "w"),
            PeoplePolicy.order(people, { it.name }, { it.photos }, { it.id }).map { it.id })
        assertEquals(PeoplePolicy.order(people, { it.name }, { it.photos }, { it.id }),
            PeoplePolicy.order(people.reversed(), { it.name }, { it.photos }, { it.id }))
    }

    @Test fun mergedAppearancesRemainRecognizableBeyondTheOldTwentySampleWindow() {
        val front = vector(1f, 0f)
        val side = vector(0f, 1f)
        val merged = List(25) { front } + side
        // Averaging this merged group would lose the distinct side profile.
        assertNull(FaceMath.bestGroup(side, mapOf("merged" to FaceMath.normalized(FloatArray(128) { i -> merged.sumOf { it[i].toDouble() }.toFloat() })), emptySet()))
        assertEquals("merged", PeoplePolicy.match(side, mapOf("merged" to merged), emptySet()))
        assertEquals("merged", PeoplePolicy.match(front, mapOf("merged" to merged), emptySet()))
    }

    @Test fun learnedVariantsStillRejectAmbiguousOrSamePhotoMatches() {
        val face = vector(1f, 0f)
        assertNull(PeoplePolicy.match(face, mapOf("a" to listOf(face), "b" to listOf(vector(.99f, .01f))), emptySet()))
        assertNull(PeoplePolicy.match(face, mapOf("a" to listOf(face)), setOf("a")))
        assertNull(PeoplePolicy.match(face, mapOf("a" to emptyList()), emptySet()))
    }

    @Test fun uncheckedPhotosPrecedeChangedPhotosAndFinishedOnes() {
        assertEquals(0, PeoplePolicy.priority(null, "new"))
        assertEquals(1, PeoplePolicy.priority("old", "new"))
        assertEquals(2, PeoplePolicy.priority("new", "new"))
    }

    @Test fun reviewPairIsSymmetricAndUnambiguousForGeneratedIds() {
        assertEquals(PeoplePolicy.pair("a", "b"), PeoplePolicy.pair("b", "a"))
        assertNotEquals(PeoplePolicy.pair("a", "b"), PeoplePolicy.pair("a", "c"))
    }
}
