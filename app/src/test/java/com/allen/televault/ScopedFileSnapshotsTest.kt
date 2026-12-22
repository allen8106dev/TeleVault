package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.VaultViewModel.FilesSnapshot
import com.allen.televault.feature.home.scopedFileSnapshots
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class ScopedFileSnapshotsTest {
    private fun file(account: Long, chat: Long) = CloudFileEntity(
        "$account:$chat:1", "file-1", account, chat, 1, 9, "photo.jpg", "image/jpeg", 42, 10, 10, "ab".repeat(32),
    )

    @Test fun restartingTheSameScopeKeepsTheLoadedCatalogUntilTheFreshQueryReturns() = runBlocking {
        withTimeout(5_000) {
            val scope = MutableStateFlow(7L to -100L)
            val queries = Channel<Pair<Long, Long>>(Channel.UNLIMITED)
            val rows = Channel<List<CloudFileEntity>>(Channel.UNLIMITED)
            val snapshots = scopedFileSnapshots(scope) { account, chat -> flow {
                queries.send(account to chat)
                for (items in rows) emit(items)
            } }
            val results = Channel<FilesSnapshot>(Channel.UNLIMITED)
            fun observe() = launch(start = CoroutineStart.UNDISPATCHED) { snapshots.collect { results.send(it) } }

            val first = observe()
            assertFalse(results.receive().loaded)
            assertEquals(7L to -100L, queries.receive())
            val oldFile = file(7, -100)
            rows.send(listOf(oldFile))
            assertEquals(listOf(oldFile), results.receive().items)
            first.cancelAndJoin()

            val second = observe()
            val retained = results.receive()
            assertTrue(retained.loadedFor(7, -100))
            assertEquals(listOf(oldFile), retained.items)
            assertEquals(7L to -100L, queries.receive())
            val updated = oldFile.copy(name = "renamed.jpg")
            rows.send(listOf(updated))
            assertEquals(listOf(updated), results.receive().items)
            second.cancelAndJoin()
        }
    }

    @Test fun accountAndDestinationChangesEmitAnEmptyScopedSnapshotBeforeNewRows() = runBlocking {
        withTimeout(5_000) {
            val scope = MutableStateFlow(7L to -100L)
            val queries = Channel<Pair<Long, Long>>(Channel.UNLIMITED)
            val rows = Channel<List<CloudFileEntity>>(Channel.UNLIMITED)
            val snapshots = scopedFileSnapshots(scope) { account, chat -> flow {
                queries.send(account to chat)
                for (items in rows) emit(items)
            } }
            val results = Channel<FilesSnapshot>(Channel.UNLIMITED)
            val observer = launch(start = CoroutineStart.UNDISPATCHED) { snapshots.collect { results.send(it) } }
            results.receive()
            queries.receive()
            rows.send(listOf(file(7, -100)))
            assertTrue(results.receive().loadedFor(7, -100))

            scope.value = 7L to -200L
            val otherDestination = results.receive()
            assertEquals(FilesSnapshot(accountId = 7, chatId = -200), otherDestination)
            assertEquals(7L to -200L, queries.receive())
            rows.send(listOf(file(7, -200)))
            assertTrue(results.receive().loadedFor(7, -200))

            scope.value = 8L to -200L
            val otherAccount = results.receive()
            assertEquals(FilesSnapshot(accountId = 8, chatId = -200), otherAccount)
            assertEquals(8L to -200L, queries.receive())
            rows.send(listOf(file(8, -200)))
            assertEquals(listOf(file(8, -200)), results.receive().items)
            observer.cancelAndJoin()
        }
    }
}
