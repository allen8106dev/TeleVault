package com.allen.televault.feature.photos

import com.allen.televault.data.local.FaceSampleEntity
import com.allen.televault.data.local.PersonEntity
import com.allen.televault.data.people.PeopleSnapshot
import com.allen.televault.domain.people.PeoplePolicy

/** Overview tiles are keyed by person; an individual person's tiles are keyed by face. */
internal fun peopleVisibleMediaKeys(
    visibleKeys: Iterable<Any>,
    personSelected: Boolean,
    covers: Map<String, FaceSampleEntity>,
    facesById: Map<String, FaceSampleEntity>,
): List<String> = visibleKeys.mapNotNull { key ->
    val id = key as? String ?: return@mapNotNull null
    (if (personSelected) facesById[id] else covers[id])?.mediaKey
}

/** Built off the UI thread; a scroll frame only reads precomputed maps/lists. */
internal data class PeoplePresentation(
    val account: Long = 0, val chat: Long = 0,
    val images: List<GalleryItem> = emptyList(),
    val byKey: Map<String, GalleryItem> = emptyMap(),
    val groups: List<PersonEntity> = emptyList(),
    val covers: Map<String, FaceSampleEntity> = emptyMap(),
    val counts: Map<String, Int> = emptyMap(),
    val photos: Map<String, List<FaceSampleEntity>> = emptyMap(),
    val overview: List<FaceSampleEntity> = emptyList(),
    val sections: Map<String, List<Pair<String, List<FaceSampleEntity>>>> = emptyMap(),
    val groupIds: Set<String> = emptySet(),
) {
    companion object {
        fun build(snapshot: PeopleSnapshot, library: List<GalleryItem>): PeoplePresentation {
            val images = library.filterNot { it.isVideo }
            val byKey = buildMap {
                images.forEach { item -> put(item.key, item); item.cloud?.key?.let { put(it, item) }; item.deviceUri?.let { put(it, item) } }
            }
            val grouped = snapshot.faces.filter { it.mediaKey in byKey }.groupBy { it.personId }
            val covers = grouped.mapValues { (_, faces) -> faces.maxWith(compareBy<FaceSampleEntity> { it.width * it.height }.thenBy { it.id }) }
            val photos = grouped.mapValues { (_, faces) -> faces.distinctBy { byKey[it.mediaKey]?.key }
                .sortedByDescending { face -> byKey[face.mediaKey]?.createdAt ?: 0L } }
            val counts = photos.mapValues { it.value.size }
            val groups = PeoplePolicy.order(snapshot.people.filter { it.id in counts }, { it.name }, { counts[it.id] ?: 0 }, { it.id })
            val formatter = java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault())
            val months = mutableMapOf<Long, String>()
            val sections = photos.mapValues { (_, faces) -> faces.groupBy { face ->
                val createdAt = byKey[face.mediaKey]?.createdAt ?: 0L
                months.getOrPut(createdAt) { formatter.format(java.util.Date(createdAt)) }
            }.toList() }
            return PeoplePresentation(snapshot.account, snapshot.chat, images, byKey, groups, covers, counts, photos,
                groups.mapNotNull { covers[it.id] }, sections, groups.mapTo(hashSetOf()) { it.id })
        }
    }
}
