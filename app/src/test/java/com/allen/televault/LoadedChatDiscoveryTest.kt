package com.allen.televault

import com.allen.televault.telegram.storage.LoadedChatDiscovery
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LoadedChatDiscoveryTest {
    @Test fun loadsMainAndArchiveCompletelyBeforeSearching() = runBlocking {
        val remaining = mutableMapOf("chatListMain" to 2, "chatListArchive" to 1)
        val matches = mutableListOf<Long>()
        val result = LoadedChatDiscovery.find(
            loadPage = { list ->
                val count = remaining.getValue(list)
                if (count == 0) false else {
                    remaining[list] = count - 1
                    matches += when (list) {
                        "chatListMain" -> if (count == 2) 41L else 42L
                        else -> 43L
                    }
                    true
                }
            },
            searchLoadedChats = {
                assertEquals(0, remaining.getValue("chatListMain"))
                assertEquals(0, remaining.getValue("chatListArchive"))
                matches.toList()
            },
        )
        assertEquals(listOf(41L, 42L, 43L), result)
    }

    @Test fun duplicateChatMatchesAreReturnedOnce() = runBlocking {
        val result = LoadedChatDiscovery.find({ false }, { listOf(7L, 7L) })
        assertEquals(listOf(7L), result)
    }

    @Test fun waitsForAsynchronousChatLoadBeforeSearching() = runBlocking {
        val loadedIds = mutableSetOf<Long>()
        val result = LoadedChatDiscovery.find(
            loadPage = { list ->
                if (list == "chatListMain" && loadedIds.isEmpty()) {
                    withContext(Dispatchers.Default) { delay(5); loadedIds += 81L }
                    true
                } else false
            },
            searchLoadedChats = { loadedIds.toList() },
        )
        assertEquals(listOf(81L), result)
    }

    @Test fun noMatchesIsARealEmptyResultAfterBothListsAreExhausted() = runBlocking {
        var loads = 0
        val result = LoadedChatDiscovery.find({ loads++; false }, { emptyList() })
        assertTrue(result.isEmpty())
        assertEquals(2, loads)
    }

    @Test fun transientLoadingFailureIsNotTranslatedToNoStorage() = runBlocking {
        try {
            LoadedChatDiscovery.find({ throw java.io.IOException("offline") }, { emptyList() })
            fail("Expected network error")
        } catch (error: java.io.IOException) {
            assertEquals("offline", error.message)
        }
    }

    @Test fun searchFailureAfterLoadingIsPropagated() = runBlocking {
        try {
            LoadedChatDiscovery.find({ false }, { throw java.io.IOException("search failed") })
            fail("Expected search error")
        } catch (error: java.io.IOException) {
            assertEquals("search failed", error.message)
        }
    }
}
