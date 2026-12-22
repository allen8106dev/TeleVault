package com.allen.televault

import com.allen.televault.data.repository.CloudThumbnailCache
import com.allen.televault.data.repository.ThumbnailFallbackBudget
import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.usecase.ThumbnailWindow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CloudThumbnailCacheTest {
    private fun file(account: Long, id: String = "stable-id") = CloudFile(id, account, -100, 12, 88,
        "image.jpg", "image/jpeg", 100, 1, 2, "hash")
    private fun cache(root: File, budget: Long = 64) = CloudThumbnailCache(root, budget,
        imageValidator = { it.isFile && it.length() in 1..CloudThumbnailCache.MAX_ITEM_BYTES.toLong() })

    @Test fun cachedPreviewDoesNotWaitForAnotherImagesNetworkRequest() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-nonblocking").toFile()
        try {
            val cache = cache(root)
            val ready = cache.get(file(1, "ready"), { byteArrayOf(42) }, { null })!!
            val fetching = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow = async {
                cache.get(file(1, "slow"), { fetching.complete(Unit); release.await(); byteArrayOf(7) }, { null })
            }
            try {
                withTimeout(5_000) { fetching.await() }
                val hit = withTimeout(2_000) {
                    cache.get(file(1, "ready"), { error("Cache hit must not fetch") }, { null })
                }
                assertEquals(ready, hit)
                assertEquals(ready, withTimeout(2_000) { cache.cached(file(1, "ready")) })
            } finally { release.complete(Unit); slow.cancelAndJoin() }
        } finally { root.deleteRecursively() }
    }

    @Test fun clearDuringDownloadPreventsStaleRequestFromRepopulatingCache() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-clear-race").toFile()
        try {
            val cache = cache(root)
            val fetching = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow = async {
                cache.get(file(1), { fetching.complete(Unit); release.await(); byteArrayOf(7) }, { null })
            }
            try {
                withTimeout(5_000) { fetching.await() }
                withTimeout(2_000) { cache.clear() }
                release.complete(Unit)
                assertNull(withTimeout(5_000) { slow.await() })
                assertEquals(0, cache.bytes())
                assertNotNull(cache.get(file(1), { byteArrayOf(8) }, { null }))
            } finally { release.complete(Unit); slow.cancelAndJoin() }
        } finally { root.deleteRecursively() }
    }

    @Test fun cancelledRequestDoesNotPreventSubsequentThumbnailReads() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-cancel").toFile()
        try {
            val cache = cache(root)
            val fetching = CompletableDeferred<Unit>()
            val slow = async {
                cache.get(file(1), { fetching.complete(Unit); CompletableDeferred<Unit>().await(); null }, { null })
            }
            withTimeout(5_000) { fetching.await() }
            slow.cancelAndJoin()
            assertNotNull(withTimeout(2_000) { cache.get(file(1), { byteArrayOf(42) }, { null }) })
            assertTrue(root.listFiles().orEmpty().none { it.extension == "partial" })
        } finally { root.deleteRecursively() }
    }

    @Test fun cachedThumbnailIsReusedWithoutAnotherCloudRequest() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-reuse").toFile()
        var requests = 0
        val cache = cache(root)
        val first = cache.get(file(1), { requests++; byteArrayOf(1, 2, 3) }, { null })
        val again = cache.get(file(1), { requests++; byteArrayOf(4) }, { null })
        assertEquals(first, again)
        assertEquals(1, requests)
        root.deleteRecursively()
    }

    @Test fun accountsNeverShareThumbnailCacheEntries() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-account").toFile()
        val cache = cache(root)
        val one = cache.get(file(1), { byteArrayOf(1) }, { null })
        val two = cache.get(file(2), { byteArrayOf(2) }, { null })
        assertNotEquals(one?.name, two?.name)
        assertEquals(2, root.listFiles()?.size)
        root.deleteRecursively()
    }

    @Test fun corruptCachedThumbnailIsDiscardedAndFetchedAgain() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-corrupt").toFile()
        val cache = CloudThumbnailCache(root, 64, imageValidator = { file ->
            file.isFile && file.readBytes().firstOrNull() == 42.toByte()
        })
        val first = cache.get(file(3), { byteArrayOf(42, 1) }, { null })!!
        first.writeBytes(byteArrayOf(0, 0))
        var fetches = 0
        val recovered = cache.get(file(3), { fetches++; byteArrayOf(42, 2) }, { null })
        assertNotNull(recovered)
        assertEquals(1, fetches)
        root.deleteRecursively()
    }

    @Test fun failedThumbnailCanRetryAndRecoveredCloudMetadataCanRefetch() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-retry").toFile()
        val cache = cache(root)
        var requests = 0
        assertNull(cache.get(file(7), { requests++; null }, { null }))
        // Simulates a reinstall: a fresh cache has no Room-derived thumbnail path, but the
        // durable account/message metadata can still be passed to the provider again.
        val afterReinstall = cache(root, budget = 64)
        val recovered = afterReinstall.get(file(7), { requests++; byteArrayOf(7, 8) }, { null })
        assertNotNull(recovered)
        assertEquals(2, requests)
        root.deleteRecursively()
    }

    @Test fun cloudImageWithoutTelegramThumbnailUsesOnlyAnAvailableCachedOriginal() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-fallback").toFile()
        val original = File(root, "verified-original.jpg").apply { writeBytes(byteArrayOf(9, 9, 9)) }
        var fallbackCalls = 0
        val cache = CloudThumbnailCache(root, 64, imageValidator = { it.isFile && it.length() > 0 && it.readBytes().firstOrNull() != 0.toByte() },
            fallbackWriter = { _, target -> fallbackCalls++; target.writeBytes(byteArrayOf(5, 5)); true })
        assertNull(cache.get(file(4), { null }, { null }))
        val preview = cache.get(file(4), { byteArrayOf(0) }, { original })
        assertNotNull(preview)
        assertEquals(1, fallbackCalls)
        root.deleteRecursively()
    }

    @Test fun cacheEvictsLeastRecentlyUsedItemsToItsBudget() = runBlocking<Unit> {
        val root = Files.createTempDirectory("tv-thumb-evict").toFile()
        val cache = cache(root, budget = 4)
        val old = cache.get(file(1, "old"), { byteArrayOf(1, 2, 3) }, { null })!!
        old.setLastModified(1)
        cache.get(file(1, "new"), { byteArrayOf(4, 5, 6) }, { null })
        assertTrue(cache.bytes() <= 4)
        assertFalse(old.exists())
        root.deleteRecursively()
    }

    @Test fun rapidScrollingKeepsOnlyVisibleAndNearbyRequests() {
        val keys = (0 until 2_000).map { "item-$it" }
        assertEquals((494..506).map { "item-$it" }, ThumbnailWindow.select(keys, 500, 500, radius = 6))
        assertEquals((0..16).map { "item-$it" }, ThumbnailWindow.select(keys, 4, 10, radius = 6))
        assertTrue(ThumbnailWindow.select(keys, 100, 99).isEmpty())
    }

    @Test fun legacyFullImageFallbackIsSizeAndSessionBandwidthLimited() {
        val budget = ThumbnailFallbackBudget(perFileLimit = 8, totalLimit = 12)
        assertTrue(budget.reserve(8))
        assertFalse(budget.reserve(5))
        assertFalse(budget.reserve(9))
        assertEquals(8, budget.usedBytes())
    }
}
