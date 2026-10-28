package com.allen.televault

import com.allen.televault.data.local.BinPolicy
import com.allen.televault.data.local.BinnedMediaEntity
import org.junit.Assert.*
import org.junit.Test

class BinPolicyTest {
    private fun item(key: String, uri: String? = "content://media/$key", cloud: String? = "7:-100:$key") = BinnedMediaEntity(
        id = "id-$key", accountId = 7, chatId = -100, mediaKey = key, deviceUri = uri, cloudKey = cloud,
        name = "$key.jpg", mimeType = "image/jpeg", size = 10, createdAt = 1, isVideo = false, binnedAt = 2,
    )

    @Test fun binnedItemsAreHiddenFromTheNormalLibrary() {
        assertFalse(BinPolicy.libraryVisible("a", "content://a", "cloud:a", setOf("a"), emptySet(), emptySet()))
        assertFalse(BinPolicy.libraryVisible("b", "content://b", "cloud:b", emptySet(), setOf("content://b"), emptySet()))
        assertFalse(BinPolicy.libraryVisible("c", null, "cloud:c", emptySet(), emptySet(), setOf("cloud:c")))
        assertTrue(BinPolicy.libraryVisible("d", "content://d", "cloud:d", emptySet(), emptySet(), emptySet()))
    }

    @Test fun restoreDoesNotCreateUploadsAndBinDoesNotExpire() {
        assertTrue(BinPolicy.restoreDoesNotUpload())
        assertFalse(BinPolicy.expiresAutomatically())
    }

    @Test fun binMoveIsLogicalAndPermanentCloudDeleteRequiresUnsharedCopy() {
        val local = item("local", cloud = null)
        val cloud = item("cloud", uri = null)
        val shared = item("shared")
        val plan = BinPolicy.planPermanentDelete(
            items = listOf(local, cloud, shared),
            albumCloudRefCounts = mapOf("7:-100:shared" to 1),
            binnedCloudRefCounts = emptyMap(),
        )
        assertEquals(listOf("content://media/local", "content://media/shared"), plan.deleteLocalUris)
        assertTrue("7:-100:cloud" in plan.deleteCloudKeys)
        assertTrue("7:-100:shared" in plan.preserveCloudKeys)
        assertFalse("7:-100:shared" in plan.deleteCloudKeys)
    }

    @Test fun mixedLocalCloudAndCombinedItemsCanBeBinnedIndependently() {
        val combined = item("combined")
        val localOnly = item("local", cloud = null)
        val cloudOnly = item("cloud", uri = null)
        val plan = BinPolicy.planPermanentDelete(
            items = listOf(combined, localOnly, cloudOnly),
            albumCloudRefCounts = emptyMap(),
            binnedCloudRefCounts = emptyMap(),
        )
        assertEquals(3, plan.mediaKeys.size)
        assertEquals(2, plan.deleteLocalUris.size)
        assertEquals(2, plan.deleteCloudKeys.size)
    }
}
