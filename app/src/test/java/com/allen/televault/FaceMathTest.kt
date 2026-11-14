package com.allen.televault

import com.allen.televault.domain.people.*
import org.junit.Assert.*
import org.junit.Test

class FaceMathTest {
    private fun vector(x: Float, y: Float = 0f) = FaceMath.normalized(FloatArray(128).apply { this[0] = x; this[1] = y })
    @Test fun ambiguousAndSamePhotoMatchesStaySeparate() {
        val query = vector(1f)
        assertEquals("a", FaceMath.bestGroup(query, mapOf("a" to query, "b" to vector(0f, 1f)), emptySet()))
        assertNull(FaceMath.bestGroup(query, mapOf("a" to query, "b" to vector(.99f, .01f)), emptySet()))
        assertNull(FaceMath.bestGroup(query, mapOf("a" to query), setOf("a")))
        assertNull(FaceMath.bestGroup(query, mapOf("a" to vector(-1f)), emptySet()))
    }
    @Test fun featureValidationRejectsNonFiniteEmptyAndWrongSizedVectors() {
        listOf(FloatArray(128), FloatArray(127), FloatArray(128) { Float.NaN }, FloatArray(128) { Float.POSITIVE_INFINITY }).forEach {
            assertThrows(IllegalArgumentException::class.java) { FaceMath.normalized(it) }
        }
        assertEquals(1f, FaceMath.cosine(vector(1f, 2f), vector(1f, 2f)), .0001f)
    }
    @Test fun alignmentRecoversTranslationRotationAndScale() {
        val canonical = floatArrayOf(38.2946f,51.6963f,73.5318f,51.5014f,56.0252f,71.7366f,41.5493f,92.3655f,70.7299f,92.2041f)
        val transformed = FloatArray(10)
        for (i in 0..4) { transformed[i*2] = -2 * canonical[i*2+1] + 300; transformed[i*2+1] = 2 * canonical[i*2] + 70 }
        val m = FaceMath.alignment(transformed)
        for (i in 0..4) {
            assertEquals(transformed[i*2], m[0]*canonical[i*2]+m[1]*canonical[i*2+1]+m[2], .001f)
            assertEquals(transformed[i*2+1], m[3]*canonical[i*2]+m[4]*canonical[i*2+1]+m[5], .001f)
        }
    }
    @Test fun suppressionKeepsDifferentFacesAndHighestScoringDuplicate() {
        val strong = FaceBox(10f,10f,40f,40f,.99f,FloatArray(10))
        val duplicate = strong.copy(x=11f,score=.95f)
        val other = strong.copy(x=100f)
        assertEquals(listOf(strong,other), FaceMath.suppress(listOf(duplicate,strong,other)))
    }
}
