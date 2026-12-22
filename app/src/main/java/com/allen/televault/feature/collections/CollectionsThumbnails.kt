package com.allen.televault.feature.collections

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.data.local.CloudFileEntity
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.allen.televault.core.common.viewport

/** Visible indices refer directly to this grid's items; discard stale layout information. */
internal fun collectionThumbnailWindow(
    items: List<GalleryItem>,
    visible: List<Pair<Int, Any>>,
): Pair<List<CloudFileEntity>, Set<String>>? {
    val positions = visible.mapNotNull { (index, key) ->
        index.takeIf { items.getOrNull(index)?.key == key }
    }
    if (positions.isEmpty()) return null
    val first = (positions.min() - 6).coerceAtLeast(0)
    val last = (positions.max() + 6).coerceAtMost(items.lastIndex)
    val window = items.subList(first, last + 1)
    val files = window.filter { it.deviceUri == null }.mapNotNull { it.cloud }.distinctBy { it.key }
    val visibleCloud = positions.mapNotNull { items[it].takeIf { item -> item.deviceUri == null }?.cloud?.key }.toSet()
    return files to visibleCloud
}

@Composable
internal fun ThumbnailWindowEffect(
    consumer: String,
    items: List<GalleryItem>,
    gridState: LazyGridState,
    vm: VaultViewModel,
) {
    // Seed a bounded window so thumbnails start loading
    // before the lazy grid has measured its first frame. Without this, the first
    // snapshotFlow emission (empty visible-items before layout) would remove the
    // window and cancel any inherited thumbnail jobs.
    LaunchedEffect(consumer, items) {
        val initialCloud = items.take(30).filter { it.deviceUri == null }.mapNotNull { it.cloud }.distinctBy { it.key }
        if (initialCloud.isNotEmpty()) vm.thumbnailWindow(consumer, initialCloud, emptySet())
    }
    LaunchedEffect(consumer, items, gridState) {
        snapshotFlow { gridState.viewport() }.map {
            val visible = gridState.layoutInfo.visibleItemsInfo.map { it.index to it.key }
            collectionThumbnailWindow(items, visible) // null keeps the previous window until layout is ready
        }.filterNotNull().distinctUntilChanged().collect { (cloudFiles, visible) -> vm.thumbnailWindow(consumer, cloudFiles, visible) }
    }
    DisposableEffect(consumer) { onDispose { vm.thumbnailWindow(consumer, emptyList()) } }
}
