package com.allen.televault.data.local

import com.allen.televault.domain.model.DevicePhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class GallerySelectionSummary(val selectedCount: Int = 0, val totalCount: Int = 0, val selectedBytes: Long = 0) {
    val allSelected: Boolean get() = totalCount > 0 && selectedCount == totalCount
}

data class GalleryGroupSelection(val selectedCount: Int = 0, val totalCount: Int = 0) {
    val allSelected: Boolean get() = totalCount > 0 && selectedCount == totalCount
}

/** O(1) item selection with aggregate byte/count tracking; bulk operations touch only cached UI flows. */
class GallerySelectionModel {
    private val lock = Any()
    private var photosByUri = emptyMap<String, DevicePhoto>()
    private var groupByUri = emptyMap<String, String>()
    private var groupUris = emptyMap<String, Set<String>>()
    private var selected = HashSet<String>()
    private var selectedByGroup = HashMap<String, Int>()
    private var selectedBytes = 0L
    private val itemFlows = HashMap<String, MutableStateFlow<Boolean>>()
    private val groupFlows = HashMap<String, MutableStateFlow<GalleryGroupSelection>>()
    private val _summary = MutableStateFlow(GallerySelectionSummary())
    val summary: StateFlow<GallerySelectionSummary> = _summary

    fun itemState(uri: String): StateFlow<Boolean> = synchronized(lock) {
        itemFlows.getOrPut(uri) { MutableStateFlow(uri in selected) }
    }

    fun releaseItemState(uri: String) = synchronized(lock) { itemFlows.remove(uri) }

    fun groupState(group: String): StateFlow<GalleryGroupSelection> = synchronized(lock) {
        groupFlows.getOrPut(group) { MutableStateFlow(groupSnapshot(group)) }
    }

    suspend fun updateDataset(photos: List<DevicePhoto>, groupOf: (DevicePhoto) -> String) = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        synchronized(lock) {
            val items = photos.mapIndexed { index, photo ->
                if (index % 256 == 0) context.ensureActive()
                groupOf(photo) to photo
            }
            photosByUri = items.associate { it.second.uri to it.second }
            groupUris = items.groupBy({ it.first }, { it.second.uri }).mapValues { (_, uris) -> uris.toSet() }
            groupByUri = items.associate { it.second.uri to it.first }
            selected.retainAll(photosByUri.keys)
            selectedByGroup = HashMap()
            selectedBytes = 0
            selected.forEachIndexed { index, uri ->
                if (index % 256 == 0) context.ensureActive()
                photosByUri[uri]?.let { photo ->
                    selectedBytes += photo.size.coerceAtLeast(0)
                    val group = groupByUri[uri]
                    if (group != null) selectedByGroup[group] = (selectedByGroup[group] ?: 0) + 1
                }
            }
            itemFlows.keys.retainAll(photosByUri.keys)
            groupFlows.keys.retainAll(groupUris.keys)
            itemFlows.forEach { (uri, flow) -> flow.value = uri in selected }
            groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
            publishSummary()
        }
    }

    fun toggle(uri: String) = synchronized(lock) {
        val photo = photosByUri[uri] ?: return@synchronized
        val group = groupByUri[uri]
        if (selected.add(uri)) {
            selectedBytes += photo.size.coerceAtLeast(0)
            if (group != null) selectedByGroup[group] = (selectedByGroup[group] ?: 0) + 1
        } else {
            selected.remove(uri)
            selectedBytes = (selectedBytes - photo.size.coerceAtLeast(0)).coerceAtLeast(0)
            if (group != null) selectedByGroup[group] = ((selectedByGroup[group] ?: 1) - 1).coerceAtLeast(0)
        }
        itemFlows[uri]?.value = uri in selected
        if (group != null) groupFlows[group]?.value = groupSnapshot(group)
        publishSummary()
    }

    suspend fun toggleGroup(group: String) = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        synchronized(lock) {
            val uris = groupUris[group].orEmpty()
            val all = uris.isNotEmpty() && (selectedByGroup[group] ?: 0) == uris.size
            var count = selectedByGroup[group] ?: 0
            uris.forEachIndexed { index, uri ->
                if (index % 256 == 0) context.ensureActive()
                val photo = photosByUri[uri] ?: return@forEachIndexed
                if (all) {
                    if (selected.remove(uri)) { selectedBytes = (selectedBytes - photo.size.coerceAtLeast(0)).coerceAtLeast(0); count-- }
                } else if (selected.add(uri)) { selectedBytes += photo.size.coerceAtLeast(0); count++ }
                itemFlows[uri]?.value = uri in selected
            }
            selectedByGroup[group] = count
            groupFlows[group]?.value = groupSnapshot(group)
            publishSummary()
        }
    }

    suspend fun toggleAll() = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        synchronized(lock) {
            if (_summary.value.allSelected) {
                selected.clear(); selectedByGroup.clear(); selectedBytes = 0
            } else {
                selected = HashSet(photosByUri.keys)
                selectedBytes = photosByUri.values.withIndex().sumOf { (index, photo) ->
                    if (index % 256 == 0) context.ensureActive()
                    photo.size.coerceAtLeast(0)
                }
                selectedByGroup = groupUris.mapValuesTo(HashMap()) { it.value.size }
            }
            itemFlows.forEach { (uri, flow) -> flow.value = uri in selected }
            groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
            publishSummary()
        }
    }

    suspend fun selectAll() = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        synchronized(lock) {
            selected = HashSet(photosByUri.keys)
            selectedBytes = photosByUri.values.withIndex().sumOf { (index, photo) ->
                if (index % 256 == 0) context.ensureActive()
                photo.size.coerceAtLeast(0)
            }
            selectedByGroup = groupUris.mapValuesTo(HashMap()) { it.value.size }
            itemFlows.forEach { (uri, flow) -> flow.value = uri in selected }
            groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
            publishSummary()
        }
    }

    suspend fun deselectAll() = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        synchronized(lock) {
            context.ensureActive()
            selected.clear(); selectedByGroup.clear(); selectedBytes = 0
            itemFlows.values.forEach { it.value = false }
            groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
            publishSummary()
        }
    }

    fun clear() = synchronized(lock) {
        selected.clear(); selectedByGroup.clear(); selectedBytes = 0
        itemFlows.values.forEach { it.value = false }
        groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
        publishSummary()
    }

    suspend fun selectedPhotos(): List<DevicePhoto> = withContext(Dispatchers.Default) {
        synchronized(lock) { selected.mapNotNull(photosByUri::get) }
    }

    private fun groupSnapshot(group: String) = GalleryGroupSelection(selectedByGroup[group] ?: 0, groupUris[group]?.size ?: 0)
    private fun publishSummary() { _summary.value = GallerySelectionSummary(selected.size, photosByUri.size, selectedBytes) }
}
