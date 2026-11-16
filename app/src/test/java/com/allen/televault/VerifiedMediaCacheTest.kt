package com.allen.televault

import com.allen.televault.data.repository.VerifiedMediaCache
import com.allen.televault.domain.model.CloudFile
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class VerifiedMediaCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private suspend fun metadata(source: File, message: Long = 1, account: Long = 7) = CloudFile("id$message", account, -100, message, 1,
        "test.jpg", "image/jpeg", source.length(), 1, 2, VerifiedMediaCache.digest(source))
    private fun original() = temp.newFile().apply { writeText("original media content") }
    @Test fun uncachedMediaDownloadsAndVerifiedCacheIsReused() = runBlocking {
        val source = original(); val cloud = metadata(source).copy(mimeType = "video/mp4"); val cache = VerifiedMediaCache(temp.newFolder())
        var downloads = 0
        repeat(2) { cache.use(cloud, 1024, { downloads++; source }) { assertEquals(source.readText(), it.readText()) } }
        assertEquals(1, downloads)
    }
    @Test fun cloudImageVideoAndAudioAreCachedOnlyAfterVerifiedDownload() = runBlocking {
        val source = original()
        val cache = VerifiedMediaCache(temp.newFolder())
        for ((message, mime) in listOf(11L to "image/jpeg", 12L to "video/mp4", 13L to "audio/ogg")) {
            var shown: File? = null
            cache.use(metadata(source, message).copy(mimeType = mime), 1024, { source }) { shown = it }
            assertNotNull(shown)
            assertTrue(VerifiedMediaCache.valid(requireNotNull(shown), metadata(source, message).copy(mimeType = mime)))
        }
    }
    @Test fun cloudOnlyVideoCanRetryAfterFailureAndOnlyVerifiedBytesReachPlayback() = runBlocking {
        val source = original()
        val cloud = metadata(source, message = 21).copy(mimeType = "video/mp4")
        val cache = VerifiedMediaCache(temp.newFolder())
        try {
            cache.use(cloud, 1024, { throw IOException("network unavailable") }) { fail("Failed download must not reach playback") }
            fail("Expected first download to fail")
        } catch (_: IOException) { }
        assertEquals(0, cache.bytes())

        var playable: File? = null
        cache.use(cloud, 1024, { source }) { playable = it }
        assertNotNull(playable)
        assertTrue(VerifiedMediaCache.valid(requireNotNull(playable), cloud))
    }

    @Test fun missingOrInvalidVideoCacheIsNeverReused() = runBlocking {
        val source = original()
        val cloud = metadata(source, message = 22).copy(mimeType = "video/mp4")
        val cache = VerifiedMediaCache(temp.newFolder())
        var first: File? = null
        cache.use(cloud, 1024, { source }) { first = it }
        requireNotNull(first).writeText("invalid local video")

        var downloadedAgain = false
        cache.use(cloud, 1024, { downloadedAgain = true; source }) {
            assertTrue(VerifiedMediaCache.valid(it, cloud))
        }
        assertTrue(downloadedAgain)
    }
    @Test fun verifiedViewingCopyCanBePromotedWithoutAnotherTelegramDownload() = runBlocking {
        val source = original(); val cloud = metadata(source); val cache = VerifiedMediaCache(temp.newFolder())
        cache.use(cloud, 1024, { source }) { }
        var reused: File? = null
        val result = cache.useIfPresent(cloud, 1024) { reused = it; "reused" }
        assertEquals("reused", result)
        assertNotNull(reused)
        assertTrue(VerifiedMediaCache.valid(requireNotNull(reused), cloud))
    }
    @Test fun concurrentOpenRequestsForSameMediaShareOneVerifiedFetch() = runBlocking {
        val source = original(); val cloud = metadata(source); val cache = VerifiedMediaCache(temp.newFolder())
        var downloads = 0
        coroutineScope {
            List(2) {
                async { cache.use(cloud, 1024, { downloads++; delay(10); source }) { assertTrue(VerifiedMediaCache.valid(it, cloud)) } }
            }.awaitAll()
        }
        assertEquals(1, downloads)
    }
    @Test fun corruptCacheIsNeverShownAndGetsReplaced() = runBlocking {
        val source = original(); val cloud = metadata(source); val cache = VerifiedMediaCache(temp.newFolder())
        cache.use(cloud, 1024, { source }) { it.writeText("x".repeat(source.length().toInt())) }
        var downloaded = false
        cache.use(cloud, 1024, { downloaded = true; source }) { assertTrue(VerifiedMediaCache.valid(it, cloud)) }
        assertTrue(downloaded)
    }
    @Test fun failedDownloadDoesNotCreateCompletedCacheEntry() = runBlocking {
        val source = original(); val cloud = metadata(source); val cache = VerifiedMediaCache(temp.newFolder())
        try { cache.use(cloud, 1024, { throw IOException("offline") }) { fail("Must not display") }; fail("Expected failure") }
        catch (_: IOException) { }
        assertEquals(0, cache.bytes())
    }
    @Test fun wrongBytesAndWrongSizeFailVerification() = runBlocking {
        val source = original(); val cloud = metadata(source)
        val bad = temp.newFile().apply { writeText("x".repeat(source.length().toInt())) }
        assertFalse(VerifiedMediaCache.valid(bad, cloud))
        bad.writeText("short"); assertFalse(VerifiedMediaCache.valid(bad, cloud))
    }
    @Test fun missingHashCannotClaimVerifiedContent() = runBlocking {
        val source = original(); val cloud = metadata(source).copy(sha256 = null)
        val cache = VerifiedMediaCache(temp.newFolder())
        try { cache.use(cloud, 1024, { source }) { fail("Unverified media") }; fail("Expected rejection") }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun activeViewerSurvivesClearAndOriginalIsNeverDeleted() = runBlocking {
        val source = original(); val cloud = metadata(source).copy(name = "voice.opus", mimeType = "audio/ogg"); val cache = VerifiedMediaCache(temp.newFolder())
        cache.use(cloud, 1024, { source }) {
            cache.clear(); assertTrue(it.isFile); assertTrue(source.isFile)
        }
        cache.clear(); assertEquals(0, cache.bytes()); assertTrue(source.isFile)
    }
    @Test fun corruptAudioNeverReachesPlaybackAndCanBeRetried() = runBlocking {
        val source = original()
        val cloud = metadata(source).copy(name = "voice.opus", mimeType = "audio/ogg")
        val corrupt = temp.newFile().apply { writeText("x".repeat(source.length().toInt())) }
        val cache = VerifiedMediaCache(temp.newFolder())
        try {
            cache.use(cloud, 1024, { corrupt }) { fail("Unverified audio must not reach playback") }
            fail("Expected hash rejection")
        } catch (_: IllegalStateException) { }
        assertEquals(0L, cache.bytes())
        cache.use(cloud, 1024, { source }) { assertTrue(VerifiedMediaCache.valid(it, cloud)) }
    }
    @Test fun budgetEvictsLeastRecentlyUsedUnleasedFiles() = runBlocking {
        val source = original(); val cache = VerifiedMediaCache(temp.newFolder()); val budget = source.length() * 2
        lateinit var first: File
        cache.use(metadata(source, 1), budget, { source }) { first = it; it.setLastModified(1000) }
        cache.use(metadata(source, 2), budget, { source }) { it.setLastModified(2000) }
        cache.use(metadata(source, 3), budget, { source }) { assertTrue(it.isFile) }
        assertFalse(first.exists()); assertTrue(cache.bytes() <= budget)
    }
    @Test fun identicalRemoteIdsInDifferentAccountsUseSeparateCacheFiles() = runBlocking {
        val source = original(); val cache = VerifiedMediaCache(temp.newFolder()); val paths = mutableListOf<String>()
        cache.use(metadata(source, account = 7), 1024, { source }) { paths += it.path }
        cache.use(metadata(source, account = 8), 1024, { source }) { paths += it.path }
        assertNotEquals(paths[0], paths[1])
    }
    @Test fun cancelledFetchLeavesNoReadablePartialFile() = runBlocking {
        val source = original(); val cache = VerifiedMediaCache(temp.newFolder())
        try { cache.use(metadata(source), 1024, { throw CancellationException() }) { fail("Cancelled fetch") } }
        catch (_: CancellationException) { }
        assertEquals(0, cache.bytes())
    }
}
