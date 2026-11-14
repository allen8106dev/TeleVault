package com.allen.televault.domain.people

internal data class FaceGroupEvidence(val id: String, val name: String, val vectors: List<FloatArray>)
internal data class FaceGroupLink(val a: String, val b: String, val score: Float, val firstSample: Int, val secondSample: Int)
internal data class FaceGroupDecision(val merge: FaceGroupLink? = null, val review: FaceGroupLink? = null)

/** SFace-specific heuristics, not Google Photos thresholds or calibrated probabilities. */
internal object FaceGroupPolicy {
    const val REVIEW_THRESHOLD = .40f
    const val STRONG_THRESHOLD = .70f
    const val REVIEW_INTERVAL_MS = 24 * 60 * 60 * 1000L

    fun decide(groups: List<FaceGroupEvidence>, blocked: Set<String>, checkpoint: () -> Unit = {}): FaceGroupDecision {
        val byId = groups.associateBy { it.id }
        val links = mutableListOf<FaceGroupLink>()
        for (i in groups.indices) for (j in i + 1 until groups.size) {
            checkpoint()
            val a = groups[i]; val b = groups[j]
            if (PeoplePolicy.pair(a.id, b.id) in blocked || a.vectors.isEmpty() || b.vectors.isEmpty()) continue
            val forward = FloatArray(a.vectors.size) { -1f }; val backward = FloatArray(b.vectors.size) { -1f }
            var peak = -1f; var first = 0; var second = 0
            for ((ai, av) in a.vectors.withIndex()) for ((bi, bv) in b.vectors.withIndex()) {
                val score = FaceMath.cosine(av, bv)
                forward[ai] = maxOf(forward[ai], score); backward[bi] = maxOf(backward[bi], score)
                if (score > peak) { peak = score; first = ai; second = bi }
            }
            // A single outlier cannot join two multi-photo groups. Require two supported appearances on each side when available.
            forward.sortDescending(); backward.sortDescending()
            val support = minOf(forward[minOf(1, forward.lastIndex)], backward[minOf(1, backward.lastIndex)])
            links += FaceGroupLink(a.id, b.id, support, first, second)
        }
        val ordered = links.sortedWith(compareByDescending<FaceGroupLink> { it.score }.thenBy { PeoplePolicy.pair(it.a, it.b) })
        val pairScores = links.associateBy { PeoplePolicy.pair(it.a, it.b) }
        fun compatible(a: String, b: String): Boolean {
            val first = byId.getValue(a).name.trim(); val second = byId.getValue(b).name.trim()
            return first.isBlank() || second.isBlank() || first.equals(second, ignoreCase = true)
        }
        val adjacent = groups.associate { it.id to mutableListOf<FaceGroupLink>() }
        for (link in links) { adjacent.getValue(link.a) += link; adjacent.getValue(link.b) += link }
        val cliqueCache = mutableMapOf<Set<String>, Boolean>()
        fun alternatives(id: String, other: String) = adjacent.getValue(id).filter { it.a != other && it.b != other }
        fun clear(link: FaceGroupLink): Boolean {
            val otherA = alternatives(link.a, link.b); val otherB = alternatives(link.b, link.a)
            if (otherA.none { link.score - it.score < FaceMath.MATCH_MARGIN } && otherB.none { link.score - it.score < FaceMath.MATCH_MARGIN }) return true
            if (link.score < STRONG_THRESHOLD) return false
            // Multiple duplicate groups can tie. Only collapse ties when every competing group is strongly consistent with every other.
            val neighbors = (otherA + otherB).filter { link.score - it.score < FaceMath.MATCH_MARGIN }
                .flatMap { listOf(it.a, it.b) }.toSet() + setOf(link.a, link.b)
            return cliqueCache.getOrPut(neighbors) { neighbors.all { a -> neighbors.all { b -> a == b || (compatible(a, b) &&
                (pairScores[PeoplePolicy.pair(a, b)]?.score ?: -1f) >= STRONG_THRESHOLD) } } }
        }
        val merge = ordered.firstOrNull {
            checkpoint()
            it.score >= FaceMath.MATCH_THRESHOLD && compatible(it.a, it.b) && clear(it)
        }
        if (merge != null) return FaceGroupDecision(merge = merge)
        // Clear negatives are not useful review questions. High scores can still be ambiguous because of competing identities or conflicting names.
        val review = ordered.firstOrNull { it.score >= REVIEW_THRESHOLD }
        return FaceGroupDecision(review = review)
    }
}
