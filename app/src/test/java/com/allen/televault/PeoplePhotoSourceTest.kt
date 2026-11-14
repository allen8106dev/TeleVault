package com.allen.televault

import com.allen.televault.data.people.*
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.domain.model.DevicePhoto
import org.junit.Assert.*
import org.junit.Test

class PeoplePhotoSourceTest {
    private val photo = DevicePhoto("content://media/7", "photo.jpg", "image/jpeg", 1, 100, 2)
    private val cloud = CloudFileEntity("1:2:3", "id", 1, 2, 3, 4, "photo.jpg", "image/jpeg", 100, 1, 2, "a".repeat(64))
    private val reference = PeopleMediaReference(cloud.key, photo.uri)
    @Test fun freeingDeviceCopyPreservesDurableIdentityAndScanSignature() {
        val before = PeoplePhotoSource.build(1, 2, listOf(reference), listOf(photo), listOf(cloud), true).single()
        val after = PeoplePhotoSource.build(1, 2, listOf(reference.copy(deviceUri = null)), emptyList(), listOf(cloud), true).single()
        assertEquals(before.key, after.key)
        assertEquals(before.signature, after.signature)
        assertNotNull(before.device)
        assertNull(after.device)
    }
    @Test fun canonicalCloudIdentityDeduplicatesAndPrefersAccessibleDeviceBytes() {
        val sources = PeoplePhotoSource.build(1, 2, listOf(reference.copy(deviceUri = null), reference), listOf(photo), listOf(cloud), true)
        assertEquals(1, sources.size)
        assertEquals(photo, sources.single().device)
    }
    @Test fun cloudAnalysisRequiresConsentAndScopedVerifiedMetadata() {
        val refs = listOf(reference.copy(deviceUri = null))
        assertTrue(PeoplePhotoSource.build(1, 2, refs, emptyList(), listOf(cloud), false).isEmpty())
        listOf(cloud.copy(accountId = 9), cloud.copy(chatId = 9), cloud.copy(sha256 = null), cloud.copy(sha256 = "invalid"), cloud.copy(mimeType = "video/mp4")).forEach {
            assertTrue(PeoplePhotoSource.build(1, 2, refs, emptyList(), listOf(it), true).isEmpty())
        }
        assertEquals(photo.uri, PeoplePhotoSource.build(1, 2, listOf(reference.copy(cloudKey = null)), listOf(photo), emptyList(), false).single().key)
    }
}
