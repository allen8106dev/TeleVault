package com.allen.televault.feature.photos

/** Built with the gallery snapshot. Each section occupies one header followed by its photos. */
internal class TimelineMonths(sections: List<Pair<String, List<*>>>) {
    private val headers = IntArray(sections.size)
    private val labels = sections.map { it.first }

    init {
        var next = 0
        sections.forEachIndexed { index, (_, items) ->
            headers[index] = next
            next += 1 + items.size
        }
    }

    /** The optional memories strip leads into the newest month. No measured tiles are needed. */
    fun labelAt(gridIndex: Int, hasMemories: Boolean): String? {
        if (labels.isEmpty()) return null
        val index = (gridIndex - if (hasMemories) 1 else 0).coerceAtLeast(0)
        val match = headers.binarySearch(index)
        return labels[if (match >= 0) match else -match - 2]
    }
}
