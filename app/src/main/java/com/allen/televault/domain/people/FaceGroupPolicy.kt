package com.allen.televault.domain.people

internal data class FaceGroupEvidence(val id: String, val name: String, val vectors: List<FloatArray>)
internal data class FaceGroupLink(val a: String, val b: String, val score: Float, val firstSample: Int, val secondSample: Int,
    val peakScore: Float)
internal data class FaceGroupDecision(val merge: FaceGroupLink? = null, val review: FaceGroupLink? = null,
    val merges: List<FaceGroupLink> = listOfNotNull(merge))

/** Bounded, memory-only cache. A changed vector selection invalidates that pair exactly. */
internal class FaceGroupScoreCache(private val capacity: Int = 120_000) {
    private data class Entry(val a: List<FloatArray>, val b: List<FloatArray>, val link: FaceGroupLink)
    private val entries = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > capacity
    }
    fun score(a: FaceGroupEvidence, b: FaceGroupEvidence, compute: () -> FaceGroupLink): FaceGroupLink {
        val key = PeoplePolicy.pair(a.id, b.id)
        val cached = entries[key]
        if (cached != null && cached.a == a.vectors && cached.b == b.vectors) return cached.link
        return compute().also { entries[key] = Entry(a.vectors, b.vectors, it) }
    }
    fun clear() = entries.clear()
}

/** SFace-specific heuristics, not Google Photos thresholds or calibrated probabilities. */
internal object FaceGroupPolicy {
    const val REVIEW_THRESHOLD = .40f
    const val STRONG_THRESHOLD = .70f
    const val NEAR_IDENTICAL_THRESHOLD = .90f
    const val REVIEW_INTERVAL_MS = 24 * 60 * 60 * 1000L // Questions resume after an explicit "Maybe later".

    fun decide(groups: List<FaceGroupEvidence>, blocked: Set<String>, anchors: Set<String>? = null, reviewBlocked: Set<String> = emptySet(),
        allowAutomaticMerge: Boolean = true, reviewGroups: Set<String>? = null,
        pendingGroups: Pair<String, String>? = null, maxMerges: Int = 1, scoreCache: FaceGroupScoreCache? = null, onAnchorScored: (String) -> Unit = {}, checkpoint: () -> Unit = {}): FaceGroupDecision {
        val byId = groups.associateBy { it.id }
        val cache = mutableMapOf<String, FaceGroupLink?>()
        fun score(aId: String, bId: String): FaceGroupLink? {
            if (aId == bId) return null
            val key = PeoplePolicy.pair(aId, bId)
            if (cache.containsKey(key)) return cache[key]
            checkpoint()
            val a = byId.getValue(minOf(aId, bId)); val b = byId.getValue(maxOf(aId, bId))
            val link = if (key in blocked || a.vectors.isEmpty() || b.vectors.isEmpty()) null else {
                fun compute(): FaceGroupLink {
                    val forward = FloatArray(a.vectors.size) { -1f }; val backward = FloatArray(b.vectors.size) { -1f }
                    val forwardMatch = IntArray(a.vectors.size); val backwardMatch = IntArray(b.vectors.size)
                    var peak = -1f
                    for ((ai, av) in a.vectors.withIndex()) for ((bi, bv) in b.vectors.withIndex()) {
                        val similarity = FaceMath.cosine(av, bv)
                        if (similarity > forward[ai]) { forward[ai] = similarity; forwardMatch[ai] = bi }
                        if (similarity > backward[bi]) { backward[bi] = similarity; backwardMatch[bi] = ai }
                        peak = maxOf(peak, similarity)
                    }
                    val first = forward.indices.sortedByDescending { forward[it] }[minOf(1, forward.lastIndex)]
                    val second = backward.indices.sortedByDescending { backward[it] }[minOf(1, backward.lastIndex)]
                    // Show the appearance limiting group confidence, rather than an obvious peak match.
                    val forwardLimits = forward[first] <= backward[second]
                    val support = minOf(forward[first], backward[second])
                    return FaceGroupLink(a.id, b.id, support,
                        if (forwardLimits) first else backwardMatch[second],
                        if (forwardLimits) forwardMatch[first] else second, peak)
                }
                scoreCache?.score(a, b, ::compute) ?: compute()
            }
            cache[key] = link
            return link
        }
        val candidates = mutableMapOf<String, FaceGroupLink>()
        for (a in groups) if (anchors == null || a.id in anchors) {
            for (b in groups) {
                val link = score(a.id, b.id) ?: continue
                if (link.score >= REVIEW_THRESHOLD) candidates[PeoplePolicy.pair(link.a, link.b)] = link
            }
            onAnchorScored(a.id)
        }
        val ordered = candidates.values.sortedWith(compareByDescending<FaceGroupLink> { it.score }.thenBy { PeoplePolicy.pair(it.a, it.b) })
        fun compatible(a: String, b: String): Boolean {
            val first = byId.getValue(a).name.trim(); val second = byId.getValue(b).name.trim()
            return first.isBlank() || second.isBlank() || first.equals(second, ignoreCase = true)
        }
        val adjacent = mutableMapOf<String, List<FaceGroupLink>>()
        fun alternatives(id: String, other: String) = adjacent.getOrPut(id) {
            // Competitors always come from the FULL index, including groups outside this batch.
            groups.mapNotNull { score(id, it.id) }
        }.filter { it.a != other && it.b != other }
        fun clear(link: FaceGroupLink): Boolean {
            val otherA = alternatives(link.a, link.b); val otherB = alternatives(link.b, link.a)
            fun nearIdentical(other: FaceGroupLink) = other.peakScore >= NEAR_IDENTICAL_THRESHOLD && other.score >= FaceMath.MATCH_THRESHOLD
            // A corroborated near-identical pair outranks weaker pose-based competitors.
            // A single shared outlier is insufficient: the existing support threshold still applies.
            if ((otherA + otherB).any { nearIdentical(it) && it.peakScore - link.peakScore >= FaceMath.MATCH_MARGIN }) return false
            if (nearIdentical(link) && (otherA + otherB).all { link.peakScore - it.peakScore >= FaceMath.MATCH_MARGIN }) return true
            if (otherA.none { link.score - it.score < FaceMath.MATCH_MARGIN } && otherB.none { link.score - it.score < FaceMath.MATCH_MARGIN }) return true
            if (link.score < STRONG_THRESHOLD) return false
            val neighbors = (otherA + otherB).filter { link.score - it.score < FaceMath.MATCH_MARGIN }
                .flatMap { listOf(it.a, it.b) }.toSet() + setOf(link.a, link.b)
            // Very large tied neighborhoods need confirmation, rather than quadratic guessing.
            if (neighbors.size > 32) return false
            return neighbors.all { a -> neighbors.all { b -> a == b ||
                (compatible(a, b) && (score(a, b)?.score ?: -1f) >= STRONG_THRESHOLD) } }
        }
        val clearPairs = mutableMapOf<String, Boolean>()
        fun mergeable(link: FaceGroupLink): Boolean = clearPairs.getOrPut(PeoplePolicy.pair(link.a, link.b)) {
            link.score >= FaceMath.MATCH_THRESHOLD && compatible(link.a, link.b) && clear(link)
        }
        val merging = mutableSetOf<String>()
        val merges = if (!allowAutomaticMerge) emptyList() else buildList {
            for (link in ordered) {
                checkpoint()
                if (size >= maxMerges.coerceAtLeast(1)) break
                if (link.a !in merging && link.b !in merging && mergeable(link)) {
                    add(link); merging += link.a; merging += link.b
                }
            }
        }
        fun reviewable(it: FaceGroupLink): Boolean {
            checkpoint()
            return it.score >= REVIEW_THRESHOLD && it.a !in merging && it.b !in merging && PeoplePolicy.pair(it.a, it.b) !in reviewBlocked &&
                (reviewGroups == null || it.a in reviewGroups && it.b in reviewGroups) &&
                (!allowAutomaticMerge || !mergeable(it))
        }
        // Re-evaluate saved questions under the current evidence/policy, even outside this window.
        val pending = pendingGroups?.takeIf { it.first in byId && it.second in byId }
            ?.let { score(it.first, it.second) }?.takeIf(::reviewable)
        val review = pending ?: ordered.firstOrNull(::reviewable)
        return FaceGroupDecision(merge = merges.firstOrNull(), review = review, merges = merges)
    }
}
