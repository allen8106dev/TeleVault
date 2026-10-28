package com.allen.televault.domain.usecase

/** Maps a visible range to a bounded nearby prefetch window for a large lazy gallery. */
object ThumbnailWindow {
    fun select(keys: List<String>, firstVisible: Int, lastVisible: Int, radius: Int = 6): List<String> {
        if (keys.isEmpty() || firstVisible < 0 || lastVisible < firstVisible) return emptyList()
        val start = (firstVisible - radius.coerceAtLeast(0)).coerceAtLeast(0)
        val end = (lastVisible + radius.coerceAtLeast(0) + 1).coerceAtMost(keys.size)
        return keys.subList(start, end).distinct()
    }

    /** Independent Photos/Albums consumers share one loader; an empty Photos window must not drop album keys. */
    fun mergeConsumers(windows: Map<String, Collection<String>>): Set<String> =
        windows.values.flatten().toSet()
}
