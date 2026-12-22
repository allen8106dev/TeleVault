package com.allen.televault.data.people

/** Batch-local exact matching index. Feature arrays are immutable and never persisted here. */
internal class PeopleScanIndex {
    internal data class Face(val id: String, val person: String, val media: String, val vector: FloatArray)
    private val faces = mutableMapOf<String, Face>()
    private val mediaFaces = mutableMapOf<String, MutableSet<String>>()
    private val personFaces = mutableMapOf<String, MutableMap<String, FloatArray>>()
    private val vectors = mutableMapOf<String, List<FloatArray>>()
    var revision: Long = -1L
        private set

    fun reset(revision: Long, values: List<Face>) {
        faces.clear(); mediaFaces.clear(); personFaces.clear(); vectors.clear()
        values.forEach(::add)
        personFaces.forEach { (id, samples) -> vectors[id] = samples.values.toList() }
        this.revision = revision
    }

    fun groups(): Map<String, List<FloatArray>> = vectors

    fun committed(expected: Long, media: String, alias: String?, added: List<Face>) {
        check(revision == expected) { "Face index revision changed." }
        require(added.all { it.media == media } && added.map { it.id }.distinct().size == added.size)
        val removed = (mediaFaces[media].orEmpty() + alias?.let { mediaFaces[it] }.orEmpty()).toSet()
        require(added.none { it.id in faces && it.id !in removed })
        val changed = removed.mapTo(hashSetOf()) { faces.getValue(it).person } + added.map { it.person }
        for (id in removed) {
            val face = faces.remove(id) ?: continue
            mediaFaces[face.media]?.remove(id)
            personFaces[face.person]?.remove(id)
        }
        mediaFaces.remove(media); if (alias != null) mediaFaces.remove(alias)
        added.forEach(::add)
        for (id in changed) {
            val samples = personFaces[id]
            if (samples.isNullOrEmpty()) { personFaces.remove(id); vectors.remove(id) }
            else vectors[id] = samples.values.toList()
        }
        // An external edit after the DB commit cannot accidentally be treated as
        // part of this index: only the known commit's next revision is recorded.
        revision = expected + 1
    }

    private fun add(face: Face) {
        check(face.id !in faces)
        faces[face.id] = face
        mediaFaces.getOrPut(face.media) { hashSetOf() } += face.id
        personFaces.getOrPut(face.person) { mutableMapOf() }[face.id] = face.vector
    }
}
