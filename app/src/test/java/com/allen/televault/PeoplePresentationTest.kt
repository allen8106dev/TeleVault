package com.allen.televault

import com.allen.televault.data.local.*
import com.allen.televault.data.people.PeopleSnapshot
import com.allen.televault.feature.photos.*
import org.junit.Assert.*
import org.junit.Test

class PeoplePresentationTest {
    @Test fun visibleThumbnailKeysFollowGridModeAndIgnoreHeaders() {
        fun face(id: String, person: String, media: String) =
            FaceSampleEntity(id, 7, -100, person, media, byteArrayOf(), .1f, .1f, .4f, .4f)
        val first = face("face-1", "person-1", "photo-1")
        val second = face("face-2", "person-2", "photo-2")
        val covers = mapOf("person-1" to first, "person-2" to second)
        val faces = mapOf(first.id to first, second.id to second)

        assertEquals(listOf("photo-2", "photo-1"),
            peopleVisibleMediaKeys(listOf("person-2", "person-1", "missing"), false, covers, faces))
        assertEquals(listOf("photo-1", "photo-2"),
            peopleVisibleMediaKeys(listOf("people-month:January 2025", "face-1", "face-2"), true, covers, faces))
    }

    @Test fun preparedSectionsKeepPhotoOrderAndDeduplicateMultipleFacesFromOnePhoto() {
        val newest = GalleryItem("new", "new.jpg", null, 1_735_689_600_000L, false, "On device")
        val older = GalleryItem("old", "old.jpg", null, 1_701_388_800_000L, false, "On device")
        fun face(id: String, media: String) = FaceSampleEntity(id, 7, -100, "person", media, byteArrayOf(), .1f, .1f, .4f, .4f)
        val snapshot = PeopleSnapshot(7, -100, true, listOf(PersonEntity("person", 7, -100, "Name")),
            listOf(face("old-face", "old"), face("new-face", "new"), face("same-photo", "new"), face("missing", "unavailable")))
        val result = PeoplePresentation.build(snapshot, listOf(older, newest))
        assertEquals(setOf("person"), result.groupIds)
        assertEquals(2, result.counts["person"])
        assertEquals(listOf("new", "old"), result.sections.getValue("person").flatMap { it.second }.map { it.mediaKey })
        assertEquals(2, result.sections.getValue("person").size)
        assertEquals(7L, result.account)
        assertEquals(-100L, result.chat)
    }
}
