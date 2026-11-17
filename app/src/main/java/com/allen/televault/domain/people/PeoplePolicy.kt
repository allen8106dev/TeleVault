package com.allen.televault.domain.people

/** Stable ranking, shared by People and review selection. */
internal object PeoplePolicy {
    fun <T> order(items: List<T>, name: (T) -> String, count: (T) -> Int, id: (T) -> String): List<T> =
        items.sortedWith(compareByDescending<T> { name(it).isNotBlank() }
            .thenByDescending(count).thenBy { name(it).trim().lowercase(java.util.Locale.ROOT) }.thenBy(id))

    fun pair(a: String, b: String): String = if (a <= b) "$a:$b" else "$b:$a"

    /** All learned appearances survive a merge; runner-up ambiguity still prevents guessing. */
    fun match(vector: FloatArray, groups: Map<String, List<FloatArray>>, excluded: Set<String>): String? {
        var best: String? = null
        var first = -Float.MAX_VALUE; var second = -Float.MAX_VALUE
        for ((id, samples) in groups) {
            if (id in excluded || samples.isEmpty()) continue
            val score = samples.maxOf { FaceMath.cosine(vector, it) }
            if (score > first) { second = first; first = score; best = id }
            else if (score > second) second = score
        }
        return best?.takeIf { first >= FaceMath.MATCH_THRESHOLD && first - second >= FaceMath.MATCH_MARGIN }
    }

    fun priority(scanned: String?, signature: String): Int = when {
        scanned == null -> 0
        scanned != signature -> 1
        else -> 2
    }

    /** Retain different poses, rather than choosing several near-identical large face crops. */
    fun diverseSamples(vectors: List<FloatArray>, limit: Int = 6): List<Int> {
        require(limit > 0)
        if (vectors.size <= limit) return vectors.indices.toList()
        val selected = mutableListOf(0)
        val similarity = FloatArray(vectors.size) { FaceMath.cosine(vectors[0], vectors[it]) }
        while (selected.size < limit) {
            val next = vectors.indices.filter { it !in selected }.minBy { similarity[it] }
            selected += next
            for (i in vectors.indices) similarity[i] = maxOf(similarity[i], FaceMath.cosine(vectors[next], vectors[i]))
        }
        return selected
    }

    fun groupWindow(ids: List<String>, after: String, limit: Int = 32): List<String> {
        require(limit > 0)
        val sorted = ids.sorted()
        return sorted.filter { it > after }.take(limit).ifEmpty { sorted.take(limit) }
    }
}

/** Reuses pose selection while immutable decoded feature arrays are unchanged. */
internal class FaceGroupSampleCache(private val capacity: Int = 4096) {
    private data class Entry(val vectors: List<FloatArray>, val selected: List<Int>)
    private val entries = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > capacity
    }
    fun select(id: String, vectors: List<FloatArray>): List<Int> {
        entries[id]?.takeIf { it.vectors == vectors }?.let { return it.selected }
        return PeoplePolicy.diverseSamples(vectors).also { entries[id] = Entry(vectors.toList(), it) }
    }
    fun clear() = entries.clear()
}
