package com.allen.televault.data.people

import com.allen.televault.domain.people.PeoplePolicy

internal data class PeopleScanBatch(val sources: List<PeoplePhotoSource>, val pending: Int, val more: Boolean) {
    /** A blocked batch waits for a source change/periodic catch-up instead of spinning behind uploads. */
    fun continueAfter(processed: Int): Boolean = more && processed > 0
}

/** A scan signature, even with zero face rows, is the durable completion checkpoint. */
internal object PeopleScanPlanner {
    fun next(sources: List<PeoplePhotoSource>, scans: Map<String, String>, canTry: (PeoplePhotoSource) -> Boolean,
        limit: Int = 24): PeopleScanBatch {
        require(limit > 0)
        val pending = sources.distinctBy { it.key }.filter { scans[it.key] != it.signature }
        val ready = pending.filter(canTry).sortedWith(compareBy<PeoplePhotoSource> {
            PeoplePolicy.priority(scans[it.key], it.signature)
        }.thenBy { it.device?.createdAt ?: it.cloud?.createdAt ?: 0L }.thenBy { it.key })
        return PeopleScanBatch(ready.take(limit), pending.size, ready.size > limit)
    }
}
