package com.allen.televault.data.people

import org.json.JSONArray
import org.json.JSONObject

/** Durable incremental work, scoped by the repository. No plaintext face features. */
internal data class PeopleComparisonQueue(
    val versions: Map<String, String> = emptyMap(),
    val pending: List<String> = emptyList(),
    val neighbors: Map<String, Set<String>> = emptyMap(),
    val crowded: Set<String> = emptySet(),
    val checked: Set<String> = emptySet(),
    val fresh: Set<String> = emptySet(),
    val refresh: Set<String> = emptySet(),
    val reviewPairs: Set<Pair<String, String>> = emptySet(),
    val merged: Int = 0,
    val pass: Int = 1, // Retained solely for migration of recorded progress.
    val policy: String = "",
) {
    val complete get() = policy.isNotEmpty() && pending.isEmpty()

    fun resume(current: Map<String, String>, policy: String): PeopleComparisonQueue {
        val live = current.keys
        if (this.policy != policy) return PeopleComparisonQueue(versions = current.toMap(), pending = live.sorted(),
            refresh = live.toSet(), merged = merged, pass = pass, policy = policy)
        val changed = (versions.keys + live).filterTo(hashSetOf()) { versions[it] != current[it] }
        val affected = if (changed.isEmpty()) emptySet() else buildSet {
            addAll(changed)
            changed.forEach { addAll(neighbors[it].orEmpty()) }
            neighbors.forEach { (id, adjacent) -> if (adjacent.any { it in changed }) add(id) }
            // Truncation never silently drops a dependency: crowded groups are
            // reconsidered after any input change, even outside their saved edges.
            addAll(crowded)
        }.intersect(live)
        return copy(versions = current.toMap(), pending = (changed.filter { it in live }.sorted() +
            affected.sorted() + pending.filter { it in live }).distinct(),
            neighbors = neighbors.filterKeys { it in live }.mapValues { (_, ids) -> ids.intersect(live) },
            reviewPairs = reviewPairs.filterTo(linkedSetOf()) { (a, b) -> a in live && b in live },
            crowded = crowded.intersect(live), checked = checked.intersect(live) - affected,
            fresh = if (changed.isEmpty()) fresh.intersect(live) else emptySet(),
            refresh = (refresh + changed).intersect(live))
    }

    fun record(processed: List<String>, observed: Map<String, Set<String>>, merges: Int): PeopleComparisonQueue {
        val live = versions.keys
        val done = processed.toSet()
        val graph = neighbors.toMutableMap()
        val overflow = crowded.toMutableSet()
        var edges = graph.values.sumOf { it.size }
        for (id in processed) {
            val links = observed.getValue(id).intersect(live) - id
            edges -= graph[id].orEmpty().size
            val saved = links.sorted().take(minOf(NEIGHBORS_PER_GROUP, (MAX_EDGES - edges).coerceAtLeast(0))).toSet()
            graph[id] = saved; edges += saved.size
            if (saved.size < links.size) overflow += id else overflow -= id
        }
        val reviews = (reviewPairs + processed.flatMap { a -> observed.getValue(a).filter { it != a }.map { b ->
            if (a < b) a to b else b to a
        } }).sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second }).take(MAX_EDGES).toSet()
        val additional = processed.filter { it in refresh }.flatMap { observed.getValue(it) }
            .filter { it in live && it !in done && it !in fresh }.distinct().sorted()
        val next = (pending.filter { it !in done } + additional).distinct()
        return copy(pending = next, neighbors = graph, crowded = overflow, reviewPairs = reviews,
            checked = (checked + done) - next.toSet(), fresh = fresh + done,
            refresh = refresh - done, merged = merged + merges)
    }

    fun invalidate(ids: Set<String>) = copy(pending = (ids.filter { it in versions }.sorted() + pending).distinct(),
        checked = checked - ids, fresh = fresh - ids, refresh = refresh + ids.intersect(versions.keys))

    fun removeReviewPair(a: String, b: String): PeopleComparisonQueue = copy(reviewPairs = reviewPairs -
        (if (a < b) a to b else b to a))

    /** IDs appear once; graph edges and work lists use compact dictionary indices. */
    fun encode(): String {
        val ids = versions.keys.sorted()
        val indices = ids.withIndex().associate { it.value to it.index }
        fun encoded(values: Collection<String>) = JSONArray(values.mapNotNull { indices[it] })
        return JSONObject().put("version", 3).put("ids", JSONArray(ids))
            .put("versions", JSONArray(ids.map { versions.getValue(it) }))
            .put("pending", encoded(pending)).put("checked", encoded(checked.sorted()))
            .put("fresh", encoded(fresh.sorted())).put("refresh", encoded(refresh.sorted()))
            .put("crowded", encoded(crowded.sorted()))
            .put("neighbors", JSONArray(neighbors.keys.sorted().map { encoded(listOf(it) + neighbors.getValue(it).sorted()) }))
            .put("reviewPairs", JSONArray(reviewPairs.mapNotNull { (a, b) ->
                val ai = indices[a]; val bi = indices[b]
                if (ai == null || bi == null) null else JSONArray(listOf(ai, bi))
            }))
            .put("merged", merged).put("pass", pass).put("policy", policy).toString()
    }

    companion object {
        const val NEIGHBORS_PER_GROUP = 16
        const val MAX_EDGES = 16_384
        fun parse(raw: String?): PeopleComparisonQueue = try {
            val json = JSONObject(requireNotNull(raw))
            if (json.getInt("version") == 1) {
                val legacy = PeopleComparisonCheckpoint.parse(raw)
                PeopleComparisonQueue(merged = legacy.merged, pass = legacy.pass)
            } else {
                val format = json.getInt("version")
                require(format == 2 || format == 3)
                val source = json.getJSONArray("ids")
                val ids = (0 until source.length()).map { source.getString(it) }
                require(ids.size == ids.toSet().size)
                fun decoded(array: JSONArray) = (0 until array.length()).map { ids[array.getInt(it)] }
                val fingerprints = json.getJSONArray("versions")
                val graph = json.getJSONArray("neighbors")
                require(fingerprints.length() == ids.size)
                val rows = (0 until graph.length()).map { decoded(graph.getJSONArray(it)) }
                require(rows.all { it.isNotEmpty() } && rows.map { it.first() }.toSet().size == rows.size)
                val neighbors = rows.associate { it.first() to it.drop(1).toSet() }
                require(neighbors.values.all { it.size <= NEIGHBORS_PER_GROUP } && neighbors.values.sumOf { it.size } <= MAX_EDGES)
                val reviewPairs = if (format >= 3) {
                    val array = json.getJSONArray("reviewPairs")
                    (0 until array.length()).mapNotNullTo(linkedSetOf()) { i ->
                        val row = array.getJSONArray(i); require(row.length() == 2)
                        val a = ids[row.getInt(0)]; val b = ids[row.getInt(1)]
                        if (a == b) null else if (a < b) a to b else b to a
                    }.also { require(it.size <= MAX_EDGES) }
                } else emptySet()
                PeopleComparisonQueue(ids.indices.associate { ids[it] to fingerprints.getString(it) },
                    decoded(json.getJSONArray("pending")).distinct(), neighbors, decoded(json.getJSONArray("crowded")).toSet(),
                    decoded(json.getJSONArray("checked")).toSet(), decoded(json.getJSONArray("fresh")).toSet(),
                    decoded(json.getJSONArray("refresh")).toSet(), reviewPairs, json.getInt("merged").also { require(it >= 0) },
                    json.getInt("pass").also { require(it > 0) }, json.getString("policy"))
            }
        } catch (_: Exception) { PeopleComparisonQueue() }
    }
}
