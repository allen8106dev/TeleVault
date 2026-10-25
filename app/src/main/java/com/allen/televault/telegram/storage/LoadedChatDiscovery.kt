package com.allen.televault.telegram.storage

/** Loads TDLib's known main and archive lists before searching its local chat cache. */
internal object LoadedChatDiscovery {
    private val lists = listOf("chatListMain", "chatListArchive")
    private const val MAX_PAGES_PER_LIST = 10_000

    /** [loadPage] returns false only when TDLib reports that list is exhausted. */
    suspend fun find(loadPage: suspend (String) -> Boolean, searchLoadedChats: suspend () -> List<Long>): List<Long> {
        for (list in lists) {
            var pages = 0
            while (loadPage(list)) {
                check(++pages <= MAX_PAGES_PER_LIST) { "Telegram chat loading did not finish. Retry storage discovery." }
            }
        }
        return searchLoadedChats().distinct()
    }
}
