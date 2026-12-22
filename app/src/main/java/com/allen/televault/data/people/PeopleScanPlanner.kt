package com.allen.televault.data.people

import com.allen.televault.domain.people.PeoplePolicy
import java.util.PriorityQueue

internal data class PeopleScanBatch(val sources: List<PeoplePhotoSource>, val pending: Int, val more: Boolean) {
    /** A blocked batch waits for a source change/periodic catch-up instead of spinning behind uploads. */
    fun continueAfter(processed: Int): Boolean = more && processed > 0
}

/** A scan signature, even with zero face rows, is the durable completion checkpoint. */
internal object PeopleScanPlanner {
    fun next(sources: List<PeoplePhotoSource>, scans: Map<String, String>, canTry: (PeoplePhotoSource) -> Boolean,
        limit: Int = 24): PeopleScanBatch {
        require(limit > 0)
        // Only a small batch is processed at a time. Keep its best candidates instead
        // of sorting and retaining the entire remaining library on every batch.
        data class Candidate(val source: PeoplePhotoSource, val priority: Int, val date: Long, val key: String)
        val order = compareBy<Candidate> { it.priority }.thenBy { it.date }.thenBy { it.key }
        val best = PriorityQueue(order.reversed())
        val seen = HashSet<String>()
        var pending = 0
        var ready = 0
        for (source in sources) {
            val key = source.key
            if (!seen.add(key)) continue
            val signature = source.signature
            val previous = scans[key]
            if (previous == signature) continue
            pending++
            if (!canTry(source)) continue
            ready++
            val candidate = Candidate(source, PeoplePolicy.priority(previous, signature),
                source.device?.createdAt ?: source.cloud?.createdAt ?: 0L, key)
            if (best.size < limit) best.add(candidate)
            else if (order.compare(candidate, best.peek()) < 0) { best.poll(); best.add(candidate) }
        }
        return PeopleScanBatch(best.sortedWith(order).map { it.source }, pending, ready > limit)
    }
}
