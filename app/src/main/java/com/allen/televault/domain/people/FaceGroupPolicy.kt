package com.allen.televault.domain.people

internal data class FaceGroupEvidence(val id: String, val name: String, val vectors: List<FloatArray>,
    val mediaKeys: List<String> = vectors.indices.map { it.toString() })
internal data class FaceGroupLink(val a: String, val b: String, val score: Float, val firstSample: Int, val secondSample: Int,
    val peakScore: Float, val corroboratedScore: Float = -1f)
internal data class FaceGroupDecision(val merge: FaceGroupLink? = null, val review: FaceGroupLink? = null,
    val merges: List<FaceGroupLink> = listOfNotNull(merge))

/** Bounded, memory-only cache. A changed vector selection invalidates that pair exactly. */
internal class FaceGroupScoreCache(private val capacity: Int = 120_000) {
    private data class Entry(val a: List<FloatArray>, val b: List<FloatArray>, val aMedia: List<String>, val bMedia: List<String>, val link: FaceGroupLink)
    private val entries = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > capacity
    }
    fun score(a: FaceGroupEvidence, b: FaceGroupEvidence, compute: () -> FaceGroupLink): FaceGroupLink {
        val key = PeoplePolicy.pair(a.id, b.id)
        val cached = entries[key]
        if (cached != null && cached.a == a.vectors && cached.b == b.vectors && cached.aMedia == a.mediaKeys && cached.bMedia == b.mediaKeys) return cached.link
        return compute().also { entries[key] = Entry(a.vectors, b.vectors, a.mediaKeys, b.mediaKeys, it) }
    }
    fun clear() = entries.clear()
}

/** SFace-specific heuristics, not Google Photos thresholds or calibrated probabilities. */
internal object FaceGroupPolicy {
    const val REVIEW_THRESHOLD = .40f
    const val REVIEW_SUPPORT_THRESHOLD = .50f
    const val POSE_REVIEW_PEAK = .75f
    const val CORROBORATED_THRESHOLD = .70f
    const val CORROBORATED_MARGIN = .08f
    const val STRONG_THRESHOLD = .60f
    const val MERGE_MARGIN = .04f
    const val NEAR_IDENTICAL_THRESHOLD = .90f
    const val REVIEW_INTERVAL_MS = 24 * 60 * 60 * 1000L // Questions resume after an explicit "Maybe later".

    suspend fun decide(groups: List<FaceGroupEvidence>, blocked: Set<String>, anchors: Set<String>? = null, reviewBlocked: Set<String> = emptySet(),
        allowAutomaticMerge: Boolean = true, reviewGroups: Set<String>? = null,
        pendingGroups: Pair<String, String>? = null, reviewCandidates: Set<Pair<String, String>> = emptySet(),
        maxMerges: Int = 1, scoreCache: FaceGroupScoreCache? = null,
        onNeighborsScored: (String, Set<String>) -> Unit = { _, _ -> },
        onAnchorScored: (String) -> Unit = {}, checkpoint: suspend () -> Unit = {}): FaceGroupDecision {
        require(groups.all { it.vectors.size == it.mediaKeys.size })
        val byId = groups.associateBy { it.id }
        val indices = byId.keys.sorted().withIndex().associate { it.value to it.index }
        // Allocate triangular rows only when visited, avoiding a UUID-pair string
        // and HashMap entry for every comparison in a fragmented library.
        val cache = arrayOfNulls<Array<FaceGroupLink?>>(groups.size)
        suspend fun score(aId: String, bId: String): FaceGroupLink? {
            if (aId == bId) return null
            checkpoint()
            val row = minOf(indices.getValue(aId), indices.getValue(bId))
            val column = maxOf(indices.getValue(aId), indices.getValue(bId)) - row - 1
            cache[row]?.get(column)?.let { return it }
            val key = PeoplePolicy.pair(aId, bId)
            val a = byId.getValue(minOf(aId, bId)); val b = byId.getValue(maxOf(aId, bId))
            val link = if (key in blocked || a.vectors.isEmpty() || b.vectors.isEmpty()) null else {
                fun compute(): FaceGroupLink {
                    val forward = FloatArray(a.vectors.size) { -1f }; val backward = FloatArray(b.vectors.size) { -1f }
                    val forwardMatch = IntArray(a.vectors.size); val backwardMatch = IntArray(b.vectors.size)
                    var peak = -1f; var peakA = 0; var peakB = 0
                    for ((ai, av) in a.vectors.withIndex()) for ((bi, bv) in b.vectors.withIndex()) {
                        val similarity = FaceMath.cosine(av, bv)
                        if (similarity > forward[ai]) { forward[ai] = similarity; forwardMatch[ai] = bi }
                        if (similarity > backward[bi]) { backward[bi] = similarity; backwardMatch[bi] = ai }
                        if (similarity > peak) { peak = similarity; peakA = ai; peakB = bi }
                    }
                    val first = forward.indices.sortedByDescending { forward[it] }[minOf(1, forward.lastIndex)]
                    val second = backward.indices.sortedByDescending { backward[it] }[minOf(1, backward.lastIndex)]
                    // Show the appearance limiting group confidence, rather than an obvious peak match.
                    val forwardLimits = forward[first] <= backward[second]
                    val support = minOf(forward[first], backward[second])
                    // A repeated matching pose is useful even when other poses lower
                    // group support. One shared crop or two faces in one photo is not
                    // independent corroboration. Only strong pairs pay this extra cost.
                    var corroborated = -1f
                    if (peak >= CORROBORATED_THRESHOLD && support >= FaceMath.MATCH_THRESHOLD) {
                        for ((ai, av) in a.vectors.withIndex()) if (a.mediaKeys[ai] != a.mediaKeys[peakA]) {
                            for ((bi, bv) in b.vectors.withIndex()) if (b.mediaKeys[bi] != b.mediaKeys[peakB])
                                corroborated = maxOf(corroborated, minOf(peak, FaceMath.cosine(av, bv)))
                        }
                    }
                    return FaceGroupLink(a.id, b.id, support,
                        if (forwardLimits) first else backwardMatch[second],
                        if (forwardLimits) forwardMatch[first] else second, peak, corroborated)
                }
                scoreCache?.score(a, b, ::compute) ?: compute()
            }
            if (link != null) {
                val values = cache[row] ?: arrayOfNulls<FaceGroupLink>(groups.size - row - 1).also { cache[row] = it }
                values[column] = link
            }
            return link
        }
        val candidates = mutableMapOf<String, FaceGroupLink>()
        for (a in groups) if (anchors == null || a.id in anchors) {
            val neighbors = hashSetOf<String>()
            for (b in groups) {
                val link = score(a.id, b.id) ?: continue
                if (link.score >= REVIEW_THRESHOLD) {
                    candidates[PeoplePolicy.pair(link.a, link.b)] = link
                    neighbors += b.id
                }
            }
            onNeighborsScored(a.id, neighbors)
            onAnchorScored(a.id)
        }
        val ordered = candidates.values.sortedWith(compareByDescending<FaceGroupLink> { it.score }.thenBy { PeoplePolicy.pair(it.a, it.b) })
        fun compatible(a: String, b: String): Boolean {
            val first = byId.getValue(a).name.trim(); val second = byId.getValue(b).name.trim()
            return first.isBlank() || second.isBlank() || first.equals(second, ignoreCase = true)
        }
        val consistentNeighborhoods = mutableMapOf<Set<String>, Boolean>()
        val fullAdjacency = mutableMapOf<String, List<FaceGroupLink>>()
        suspend fun clear(link: FaceGroupLink): Boolean {
            fun nearIdentical(other: FaceGroupLink) = other.peakScore >= NEAR_IDENTICAL_THRESHOLD && other.score >= FaceMath.MATCH_THRESHOLD
            val near = nearIdentical(link)
            val corroborated = link.corroboratedScore >= CORROBORATED_THRESHOLD
            val distinctive = near || corroborated
            val peakMargin = if (near) MERGE_MARGIN else CORROBORATED_MARGIN
            var peakClear = distinctive
            val neighbors = mutableSetOf(link.a, link.b)
            // Reject an already ambiguous weak pair immediately. Eagerly constructing
            // both full adjacency lists expanded a 32-anchor window to the entire
            // quadratic index, including pairs irrelevant to any possible merge.
            // A successful decision still checks competitors from the FULL index.
            for (id in listOf(link.a, link.b)) {
              val alternatives = if (distinctive || link.score >= STRONG_THRESHOLD) {
                  fullAdjacency[id] ?: groups.mapNotNull { score(id, it.id) }.also { fullAdjacency[id] = it }
              } else null
              if (alternatives == null) for (group in groups) {
                val other = score(id, group.id) ?: continue
                if (other.a == link.a && other.b == link.b) continue
                if ((nearIdentical(other) || other.corroboratedScore >= CORROBORATED_THRESHOLD) && other.peakScore - link.peakScore >= MERGE_MARGIN) return false
                if (link.peakScore - other.peakScore < peakMargin) peakClear = false
                if (link.score - other.score < MERGE_MARGIN) {
                    if (link.score < STRONG_THRESHOLD && !distinctive) return false
                    neighbors += other.a; neighbors += other.b
                }
              }
              for (other in alternatives.orEmpty()) {
                checkpoint()
                if (other.a == link.a && other.b == link.b) continue
                if ((nearIdentical(other) || other.corroboratedScore >= CORROBORATED_THRESHOLD) && other.peakScore - link.peakScore >= MERGE_MARGIN) return false
                if (link.peakScore - other.peakScore < peakMargin) peakClear = false
                if (link.score - other.score < MERGE_MARGIN) {
                    if (link.score < STRONG_THRESHOLD && !distinctive) return false
                    neighbors += other.a; neighbors += other.b
                }
              }
            }
            // A corroborated near-identical pair outranks weaker pose-based competitors.
            // A single shared outlier is insufficient: the existing support threshold still applies.
            if (peakClear || neighbors.size == 2) return true
            if (link.score < STRONG_THRESHOLD) return false
            // Size alone is not ambiguity. Verify every edge (including negatives
            // and conflicting names), once per identical neighborhood this window.
            val neighborhood = neighbors.toSet()
            return consistentNeighborhoods[neighborhood] ?: run {
                val members = neighbors.toList()
                members.indices.all { a -> (a + 1 until members.size).all { b ->
                    compatible(members[a], members[b]) && (score(members[a], members[b])?.score ?: -1f) >= STRONG_THRESHOLD
                } }
            }.also { consistentNeighborhoods[neighborhood] = it }
        }
        val clearPairs = mutableMapOf<String, Boolean>()
        suspend fun mergeable(link: FaceGroupLink): Boolean {
            val pair = PeoplePolicy.pair(link.a, link.b)
            return clearPairs[pair] ?: (link.score >= FaceMath.MATCH_THRESHOLD && compatible(link.a, link.b) && clear(link))
                .also { clearPairs[pair] = it }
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
        val relevantReviews = mutableMapOf<String, Boolean>()
        suspend fun relevantReview(link: FaceGroupLink): Boolean {
            val pair = PeoplePolicy.pair(link.a, link.b)
            relevantReviews[pair]?.let { return it }
            // Weak, isolated resemblance is not a useful question. Keep a narrow
            // escape for pose/age groups with a strong overlapping appearance.
            val result = if (link.score < REVIEW_SUPPORT_THRESHOLD && link.peakScore < POSE_REVIEW_PEAK) false
            else listOf(link.a, link.b).all { id ->
                groups.none { other ->
                    if (other.id == id || other.id == link.a || other.id == link.b || other.id in merging ||
                        (reviewGroups != null && other.id !in reviewGroups)) false
                    else {
                        val alternative = score(id, other.id)
                        alternative != null && alternative.score - link.score > MERGE_MARGIN &&
                            alternative.peakScore - link.peakScore > MERGE_MARGIN
                    }
                }
            }
            relevantReviews[pair] = result
            return result
        }
        suspend fun reviewable(it: FaceGroupLink): Boolean {
            checkpoint()
            return it.score >= REVIEW_THRESHOLD && it.a !in merging && it.b !in merging && PeoplePolicy.pair(it.a, it.b) !in reviewBlocked &&
                (reviewGroups == null || it.a in reviewGroups && it.b in reviewGroups) &&
                (!allowAutomaticMerge || !mergeable(it)) && relevantReview(it)
        }
        // Re-evaluate saved questions under the current evidence/policy, even outside this window.
        val pendingLink = pendingGroups?.takeIf { it.first in byId && it.second in byId }
            ?.let { score(it.first, it.second) }
        val pending = pendingLink?.takeIf { reviewable(it) }
        val savedCandidate = reviewCandidates.mapNotNull { (a, b) ->
            if (a !in byId || b !in byId) null else score(a, b)
        }.sortedByDescending { it.score }.firstOrNull { reviewable(it) }
        val review = pending ?: savedCandidate ?: ordered.firstOrNull { reviewable(it) }
        return FaceGroupDecision(merge = merges.firstOrNull(), review = review, merges = merges)
    }
}
