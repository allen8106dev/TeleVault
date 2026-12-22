package com.allen.televault

import com.allen.televault.data.local.FaceSampleEntity
import com.allen.televault.data.people.sameFaceSamples
import org.junit.Assert.*
import org.junit.Test

class PeopleSnapshotEqualityTest {
    private val face = FaceSampleEntity("face", 7, -100, "person", "media", byteArrayOf(1, 2), .1f, .2f, .3f, .4f)

    @Test fun reloadedEncryptedBytesDoNotInvalidateThePeoplePresentation() {
        assertTrue(sameFaceSamples(listOf(face), listOf(face.copy(features = face.features.copyOf()))))
        assertTrue(sameFaceSamples(emptyList(), emptyList()))
    }

    @Test fun regroupingGeometryFeaturesAndScopeChangesAlwaysInvalidateIt() {
        val changes = listOf(face.copy(personId = "merged"), face.copy(mediaKey = "other-media"),
            face.copy(features = byteArrayOf(1, 3)), face.copy(x = .5f), face.copy(width = .5f),
            face.copy(accountId = 8), face.copy(chatId = -200), face.copy(id = "other-face"))
        changes.forEach { changed -> assertFalse(sameFaceSamples(listOf(face), listOf(changed))) }
        assertFalse(sameFaceSamples(listOf(face), emptyList()))
        val second = face.copy(id = "second")
        assertFalse(sameFaceSamples(listOf(face, second), listOf(second, face)))
    }
}
