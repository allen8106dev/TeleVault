package com.allen.televault.domain.people

/** Stable ranking, shared by People and review selection. */
internal object PeoplePolicy {
    fun <T> order(items: List<T>, name: (T) -> String, count: (T) -> Int, id: (T) -> String): List<T> =
        items.sortedWith(compareByDescending<T> { name(it).isNotBlank() }
            .thenByDescending(count).thenBy { name(it).trim().lowercase(java.util.Locale.ROOT) }.thenBy(id))

    fun pair(a: String, b: String): String = listOf(a, b).sorted().joinToString(":")

    /** All learned appearances survive a merge; runner-up ambiguity still prevents guessing. */
    fun match(vector: FloatArray, groups: Map<String, List<FloatArray>>, excluded: Set<String>): String? {
        val scores = groups.asSequence().filter { it.key !in excluded && it.value.isNotEmpty() }
            .map { (id, samples) -> id to samples.maxOf { FaceMath.cosine(vector, it) } }
            .sortedByDescending { it.second }.take(2).toList()
        val best = scores.firstOrNull() ?: return null
        return best.first.takeIf { best.second >= FaceMath.MATCH_THRESHOLD &&
            (scores.size == 1 || best.second - scores[1].second >= FaceMath.MATCH_MARGIN) }
    }

    fun priority(scanned: String?, signature: String): Int = when {
        scanned == null -> 0
        scanned != signature -> 1
        else -> 2
    }
}
