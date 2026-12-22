package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.photos.PhotosThumbnailState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PhotosThumbnailStateTest {
    private fun file(id: Long) = CloudFileEntity("1:2:$id", "id$id", 1, 2, id, 1,
        "image.jpg", "image/jpeg", 100, 1, 1, "hash")

    @Test fun returningSubscribedTileRevalidatesItsRetainedCachePath() = runBlocking {
        var loads = 0
        val loader = PhotosThumbnailState(this, { _, _ -> File("preview-${++loads}.jpg") }, { "error" })
        val file = file(1)
        val observed = loader.state(file.key)
        val observer = launch { observed.collect {} }
        try {
            yield()
            loader.window(listOf(file), setOf(file.key))
            yield()
            loader.window(emptyList())
            assertEquals("preview-1.jpg", observed.value.path)
            loader.window(listOf(file), setOf(file.key))
            yield()
            assertEquals("preview-2.jpg", observed.value.path)
            assertEquals(2, loads)
        } finally {
            observer.cancel()
            loader.cancelAndReset()
        }
    }

    @Test fun visibilityChangesDoNotRestartAnInFlightThumbnail() = runBlocking {
        val result = CompletableDeferred<File?>()
        val requests = mutableListOf<Boolean>()
        val loader = PhotosThumbnailState(this, { _, fallback -> requests += fallback; result.await() }, { "error" })
        val file = file(1)
        val observed = loader.state(file.key)
        try {
            loader.window(listOf(file))
            yield()
            loader.window(listOf(file), setOf(file.key))
            yield()
            assertEquals(listOf(false), requests)
            result.complete(File("preview.jpg"))
            yield()
            assertEquals("preview.jpg", observed.value.path)
            loader.window(listOf(file))
            yield()
            assertEquals(1, requests.size)
        } finally { loader.cancelAndReset() }
    }

    @Test fun missingPreloadPromotesToFallbackOnlyOnceItBecomesVisible() = runBlocking {
        val preload = CompletableDeferred<File?>()
        val calls = Channel<Boolean>(Channel.UNLIMITED)
        val loader = PhotosThumbnailState(this, { _, fallback ->
            calls.send(fallback)
            if (fallback) File("fallback.jpg") else preload.await()
        }, { "error" })
        val file = file(1)
        try {
            loader.window(listOf(file))
            assertFalse(withTimeout(2_000) { calls.receive() })
            loader.window(listOf(file), setOf(file.key))
            preload.complete(null)
            assertTrue(withTimeout(2_000) { calls.receive() })
            yield()
            assertEquals("fallback.jpg", loader.state(file.key).value.path)
            loader.window(listOf(file), setOf(file.key))
            yield()
            assertTrue(calls.tryReceive().isFailure)
        } finally { loader.cancelAndReset() }
    }

    @Test fun composedTileKeepsItsFlowAcrossWindowEvictionAndReturn() = runBlocking {
        val loader = PhotosThumbnailState(this, { file, _ -> File("${file.id}.jpg") }, { "error" })
        val first = file(1)
        val second = file(2)
        val observed = loader.state(first.key)
        try {
            loader.window(listOf(first), setOf(first.key))
            yield()
            loader.window(listOf(second), setOf(second.key))
            yield()
            loader.window(listOf(first), setOf(first.key))
            yield()
            assertSame(observed, loader.state(first.key))
            assertEquals("id1.jpg", observed.value.path)
            loader.cancelAndReset()
            assertNull(observed.value.path)
            assertNotSame(observed, loader.state(first.key))
        } finally { loader.cancelAndReset() }
    }

    @Test fun visibleRequestsAreQueuedBeforeSpeculativeNeighbors() = runBlocking {
        val requests = mutableListOf<String>()
        val loader = PhotosThumbnailState(this, { file, _ -> requests += file.key; null }, { "error" })
        val files = (1L..4L).map(::file)
        try {
            loader.window(files, setOf(files[2].key))
            yield()
            assertEquals(files[2].key, requests.first())
            assertEquals(4, requests.size)
        } finally { loader.cancelAndReset() }
    }

    @Test fun missingThumbnailIsNotRepeatedOnEveryScrollButCanPromoteAndReenter() = runBlocking {
        val calls = mutableListOf<Boolean>()
        val first = file(1)
        val loader = PhotosThumbnailState(this, { item, fallback ->
            if (item == first) calls += fallback
            null
        }, { "error" })
        try {
            repeat(4) { loader.window(listOf(first, file(2L + it))); yield() }
            repeat(4) { loader.window(listOf(first, file(6L + it)), setOf(first.key)); yield() }
            assertEquals(listOf(false, true), calls)
            loader.window(emptyList())
            loader.window(listOf(first))
            yield()
            assertEquals(listOf(false, true, false), calls)
        } finally { loader.cancelAndReset() }
    }
}
