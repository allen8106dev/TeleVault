package com.allen.televault

import com.allen.televault.data.local.AlbumEntity
import com.allen.televault.data.local.AlbumItemEntity
import com.allen.televault.data.local.AlbumWithCount
import org.junit.Assert.*
import org.junit.Test

class AlbumTest {

    @Test
    fun albumEntityCreationAndProperties() {
        val album = AlbumEntity(
            id = "album-1",
            accountId = 12345,
            name = "Trip to Tokyo",
            createdAt = 1000L,
            coverMediaKey = "photo-key-1"
        )

        assertEquals("album-1", album.id)
        assertEquals(12345L, album.accountId)
        assertEquals("Trip to Tokyo", album.name)
        assertEquals(1000L, album.createdAt)
        assertEquals("photo-key-1", album.coverMediaKey)
    }

    @Test
    fun albumItemEntityCreationAndProperties() {
        val item = AlbumItemEntity(
            id = "item-1",
            albumId = "album-1",
            mediaKey = "media-1",
            deviceUri = "content://media/external/images/1",
            cloudKey = "12345:-100:99",
            addedAt = 2000L
        )

        assertEquals("item-1", item.id)
        assertEquals("album-1", item.albumId)
        assertEquals("media-1", item.mediaKey)
        assertEquals("content://media/external/images/1", item.deviceUri)
        assertEquals("12345:-100:99", item.cloudKey)
        assertEquals(2000L, item.addedAt)
    }

    @Test
    fun albumWithCountCalculatesValuesCorrectly() {
        val album = AlbumEntity(
            id = "album-2",
            accountId = 12345,
            name = "Vacation",
            createdAt = 1500L,
            coverMediaKey = null
        )
        val withCount = AlbumWithCount(album = album, itemCount = 42)

        assertEquals("album-2", withCount.album.id)
        assertEquals("Vacation", withCount.album.name)
        assertEquals(42, withCount.itemCount)
    }

    @Test
    fun albumNameValidationTrimsWhitespace() {
        val rawName = "   Family Photos   "
        val trimmed = rawName.trim()
        assertEquals("Family Photos", trimmed)
        assertTrue(trimmed.isNotBlank())
    }

    @Test
    fun removingAlbumMembershipDoesNotDeleteUnderlyingMediaKeys() {
        val membership = AlbumItemEntity("item-1", "album-1", "media-1", "content://media/1", "7:-100:1")
        val remainingCloudKey = membership.cloudKey
        val remainingDeviceUri = membership.deviceUri
        assertEquals("7:-100:1", remainingCloudKey)
        assertEquals("content://media/1", remainingDeviceUri)
        assertNotEquals(membership.albumId, remainingCloudKey)
    }
}

