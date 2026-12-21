package com.allen.televault.data.local

import com.allen.televault.domain.model.DevicePhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class GallerySelectionSummary(val selectedCount: Int = 0, val totalCount: Int = 0, val selectedBytes: Long = 0, val revision: Long = 0) {
    val allSelected: Boolean get() = totalCount > 0 && selectedCount == totalCount
}

data class GalleryGroupSelection(val selectedCount: Int = 0, val totalCount: Int = 0) {
    val allSelected: Boolean get() = totalCount > 0 && selectedCount == totalCount
}

/** Stable gallery selection identity. Keys are GalleryItem keys, never grid positions. */
data class GallerySelectable(
    val key: String,
    val size: Long,
    val createdAt: Long = 0,
    val isVideo: Boolean = false,
    val deviceUri: String? = null,
    val cloudKey: String? = null,
    val name: String = "",
    val mimeType: String = "",
)

/** O(1) item selection with aggregate byte/count tracking; bulk operations touch only cached UI flows. */
class GallerySelectionModel {
    private val lock = Any()
    private var itemsByKey = emptyMap<String, GallerySelectable>()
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
        val items = photos.map { photo ->
            GallerySelectable(photo.uri, photo.size, photo.createdAt, photo.mimeType.startsWith("video/"), photo.uri, null, photo.name, photo.mimeType)
        }
        val photoMap = photos.associateBy { it.uri }
        replaceDataset(items, photoMap, groupOf = { selectable ->
            photoMap[selectable.key]?.let(groupOf) ?: ""
        })
    }

    suspend fun updateMedia(
        items: List<GallerySelectable>,
        photos: Map<String, DevicePhoto>,
        groupOf: (GallerySelectable) -> String,
    ) = withContext(Dispatchers.Default) {
        replaceDataset(items, photos, groupOf)
    }

    /** Replaces the displayed dataset and selects verified keys in one locked update. */
    suspend fun updateMediaAndSelect(
        items: List<GallerySelectable>,
        photos: Map<String, DevicePhoto>,
        keys: Collection<String>,
        groupOf: (GallerySelectable) -> String,
    ) = withContext(Dispatchers.Default) {
        replaceDataset(items, photos, groupOf, selectKeys = keys.toSet())
    }

    private suspend fun replaceDataset(
        items: List<GallerySelectable>,
        photos: Map<String, DevicePhoto>,
        groupOf: (GallerySelectable) -> String,
        selectKeys: Set<String>? = null,
    ) {
        val context = currentCoroutineContext()
        // Formatting dates and indexing the whole library must not hold the lock used by
        // visible grid cells on the UI thread. Publish only the finished indexes under it.
        val grouped = items.mapIndexed { index, item ->
            if (index % 256 == 0) context.ensureActive()
            groupOf(item) to item
        }
        val nextItems = grouped.associate { it.second.key to it.second }
        val nextGroups = grouped.groupBy({ it.first }, { it.second.key }).mapValues { (_, keys) -> keys.toSet() }
        val nextGroupByUri = grouped.associate { it.second.key to it.first }
        context.ensureActive()
        synchronized(lock) {
            context.ensureActive()
            if (items.isEmpty() && selected.isNotEmpty() && itemsByKey.isNotEmpty()) {
                // A transient empty snapshot must not wipe an active selection.
                return
            }
            itemsByKey = nextItems
            photosByUri = photos
            groupUris = nextGroups
            groupByUri = nextGroupByUri
            if (selectKeys == null) selected.retainAll(itemsByKey.keys)
            else selected = HashSet(selectKeys.filter(itemsByKey::containsKey))
            selectedByGroup = HashMap()
            selectedBytes = 0
            selected.forEachIndexed { index, key ->
                if (index % 256 == 0) context?.ensureActive()
                itemsByKey[key]?.let { item ->
                    selectedBytes += item.size.coerceAtLeast(0)
                    val group = groupByUri[key]
                    if (group != null) selectedByGroup[group] = (selectedByGroup[group] ?: 0) + 1
                }
            }
            itemFlows.keys.retainAll(itemsByKey.keys)
            groupFlows.keys.retainAll(groupUris.keys)
            itemFlows.forEach { (key, flow) -> flow.value = key in selected }
            groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
            publishSummary()
        }
    }

    fun toggle(uri: String) = synchronized(lock) {
        val item = itemsByKey[uri] ?: return@synchronized
        val group = groupByUri[uri]
        if (selected.add(uri)) {
            selectedBytes += item.size.coerceAtLeast(0)
            if (group != null) selectedByGroup[group] = (selectedByGroup[group] ?: 0) + 1
        } else {
            selected.remove(uri)
            selectedBytes = (selectedBytes - item.size.coerceAtLeast(0)).coerceAtLeast(0)
            if (group != null) selectedByGroup[group] = ((selectedByGroup[group] ?: 1) - 1).coerceAtLeast(0)
        }
        itemFlows[uri]?.value = uri in selected
        if (group != null) groupFlows[group]?.value = groupSnapshot(group)
        publishSummary()
    }

    /** Adds an item to the current selection without toggling an already selected item off. */
    fun isSelected(key: String): Boolean = synchronized(lock) { key in selected }

    fun setSelected(key: String, value: Boolean) = synchronized(lock) {
        if ((key in selected) != value) toggle(key)
    }

    fun selectKey(key: String) = synchronized(lock) {
        val item = itemsByKey[key] ?: return@synchronized
        if (!selected.add(key)) return@synchronized
        selectedBytes += item.size.coerceAtLeast(0)
        val group = groupByUri[key]
        if (group != null) selectedByGroup[group] = (selectedByGroup[group] ?: 0) + 1
        itemFlows[key]?.value = true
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
                val item = itemsByKey[uri] ?: return@forEachIndexed
                if (all) {
                    if (selected.remove(uri)) { selectedBytes = (selectedBytes - item.size.coerceAtLeast(0)).coerceAtLeast(0); count-- }
                } else if (selected.add(uri)) { selectedBytes += item.size.coerceAtLeast(0); count++ }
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
                selected = HashSet(itemsByKey.keys)
                selectedBytes = itemsByKey.values.withIndex().sumOf { (index, item) ->
                    if (index % 256 == 0) context.ensureActive()
                    item.size.coerceAtLeast(0)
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
            selected = HashSet(itemsByKey.keys)
            selectedBytes = itemsByKey.values.withIndex().sumOf { (index, item) ->
                if (index % 256 == 0) context.ensureActive()
                item.size.coerceAtLeast(0)
            }
            selectedByGroup = groupUris.mapValuesTo(HashMap()) { it.value.size }
            itemFlows.forEach { (uri, flow) -> flow.value = uri in selected }
            groupFlows.forEach { (group, flow) -> flow.value = groupSnapshot(group) }
            publishSummary()
        }
    }

    suspend fun selectKeys(keys: Collection<String>) = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        synchronized(lock) {
            selected.clear(); selectedByGroup.clear(); selectedBytes = 0
            keys.forEachIndexed { index, key ->
                if (index % 256 == 0) context.ensureActive()
                val item = itemsByKey[key] ?: return@forEachIndexed
                if (selected.add(key)) {
                    selectedBytes += item.size.coerceAtLeast(0)
                    val group = groupByUri[key]
                    if (group != null) selectedByGroup[group] = (selectedByGroup[group] ?: 0) + 1
                }
            }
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
        synchronized(lock) {
            selected.mapNotNull { key ->
                val uri = itemsByKey[key]?.deviceUri ?: key
                photosByUri[uri]
            }
        }
    }

    suspend fun selectedItems(): List<GallerySelectable> = withContext(Dispatchers.Default) {
        synchronized(lock) { selected.mapNotNull(itemsByKey::get) }
    }

    fun snapshotKeys(): Set<String> = synchronized(lock) { selected.toSet() }

    private fun groupSnapshot(group: String) = GalleryGroupSelection(selectedByGroup[group] ?: 0, groupUris[group]?.size ?: 0)
    private fun publishSummary() { _summary.value = GallerySelectionSummary(selected.size, itemsByKey.size, selectedBytes, _summary.value.revision + 1) }
}
