package com.allen.televault.domain.people

internal data class FaceGroupEvidence(val id: String, val name: String, val vectors: List<FloatArray>)
internal data class FaceGroupLink(val a: String, val b: String, val score: Float, val firstSample: Int, val secondSample: Int)
internal data class FaceGroupDecision(val merge: FaceGroupLink? = null, val review: FaceGroupLink? = null)

/** SFace-specific heuristics, not Google Photos thresholds or calibrated probabilities. */
internal object FaceGroupPolicy {
    const val REVIEW_THRESHOLD = .40f
    const val STRONG_THRESHOLD = .70f
    const val REVIEW_INTERVAL_MS = 24 * 60 * 60 * 1000L // Per-pair snooze after an explicit "Not sure".

    fun decide(groups: List<FaceGroupEvidence>, blocked: Set<String>, anchors: Set<String>? = null, reviewBlocked: Set<String> = emptySet(),
        checkpoint: () -> Unit = {}): FaceGroupDecision {
        val byId = groups.associateBy { it.id }
        val cache = mutableMapOf<String, FaceGroupLink?>()
        fun score(aId: String, bId: String): FaceGroupLink? {
            if (aId == bId) return null
            val key = PeoplePolicy.pair(aId, bId)
            if (cache.containsKey(key)) return cache[key]
            checkpoint()
            val a = byId.getValue(minOf(aId, bId)); val b = byId.getValue(maxOf(aId, bId))
            val link = if (key in blocked || a.vectors.isEmpty() || b.vectors.isEmpty()) null else {
                val forward = FloatArray(a.vectors.size) { -1f }; val backward = FloatArray(b.vectors.size) { -1f }
                var peak = -1f; var first = 0; var second = 0
                for ((ai, av) in a.vectors.withIndex()) for ((bi, bv) in b.vectors.withIndex()) {
                    val similarity = FaceMath.cosine(av, bv)
                    forward[ai] = maxOf(forward[ai], similarity); backward[bi] = maxOf(backward[bi], similarity)
                    if (similarity > peak) { peak = similarity; first = ai; second = bi }
                }
                forward.sortDescending(); backward.sortDescending()
                val support = minOf(forward[minOf(1, forward.lastIndex)], backward[minOf(1, backward.lastIndex)])
                FaceGroupLink(a.id, b.id, support, first, second)
            }
            cache[key] = link
            return link
        }
        val candidates = mutableMapOf<String, FaceGroupLink>()
        for (a in groups) if (anchors == null || a.id in anchors) for (b in groups) {
            val link = score(a.id, b.id) ?: continue
            if (link.score >= REVIEW_THRESHOLD) candidates[PeoplePolicy.pair(link.a, link.b)] = link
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
            if (otherA.none { link.score - it.score < FaceMath.MATCH_MARGIN } && otherB.none { link.score - it.score < FaceMath.MATCH_MARGIN }) return true
            if (link.score < STRONG_THRESHOLD) return false
            val neighbors = (otherA + otherB).filter { link.score - it.score < FaceMath.MATCH_MARGIN }
                .flatMap { listOf(it.a, it.b) }.toSet() + setOf(link.a, link.b)
            // Very large tied neighborhoods need confirmation, rather than quadratic guessing.
            if (neighbors.size > 32) return false
            return neighbors.all { a -> neighbors.all { b -> a == b ||
                (compatible(a, b) && (score(a, b)?.score ?: -1f) >= STRONG_THRESHOLD) } }
        }
        val merge = ordered.take(64).firstOrNull {
            checkpoint()
            it.score >= FaceMath.MATCH_THRESHOLD && compatible(it.a, it.b) && clear(it)
        }
        return if (merge != null) FaceGroupDecision(merge = merge) else FaceGroupDecision(review = ordered.firstOrNull { PeoplePolicy.pair(it.a, it.b) !in reviewBlocked })
    }
}
