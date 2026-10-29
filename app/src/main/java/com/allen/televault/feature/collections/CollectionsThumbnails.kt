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
import kotlinx.coroutines.flow.filterNotNull

@Composable
internal fun ThumbnailWindowEffect(
    consumer: String,
    items: List<GalleryItem>,
    gridState: LazyGridState,
    vm: VaultViewModel,
) {
    // Seed the window immediately with all cloud files so thumbnails start loading
    // before the lazy grid has measured its first frame. Without this, the first
    // snapshotFlow emission (empty visible-items before layout) would remove the
    // window and cancel any inherited thumbnail jobs.
    LaunchedEffect(consumer, items) {
        val allCloud = items.mapNotNull { it.cloud }.distinctBy { it.key }
        if (allCloud.isNotEmpty()) vm.thumbnailWindow(consumer, allCloud, emptySet())
    }
    LaunchedEffect(consumer, items, gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo.visibleItemsInfo
            val byKey = items.withIndex().associate { it.value.key to it.index }
            val positions = info.mapNotNull { vis -> (vis.key as? String)?.let(byKey::get) }
            if (positions.isEmpty()) null  // not yet measured; keep existing window
            else {
                val first = (positions.min() - 6).coerceAtLeast(0)
                val last = (positions.max() + 6).coerceAtMost(items.lastIndex)
                val window = items.subList(first, last + 1)
                val cloudFiles = window.mapNotNull { it.cloud }.distinctBy { it.key }
                val visible = info.mapNotNull { vis -> items.find { it.key == vis.key }?.cloud?.key }.toSet()
                cloudFiles to visible
            }
        }.filterNotNull().collect { (cloudFiles, visible) -> vm.thumbnailWindow(consumer, cloudFiles, visible) }
    }
    DisposableEffect(consumer) { onDispose { vm.thumbnailWindow(consumer, emptyList()) } }
}
