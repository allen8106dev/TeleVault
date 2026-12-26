package com.allen.televault.core.common

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull

/** Compare constant-size boundaries before allocating thumbnail/face lookup windows. */
internal data class GridViewport(val firstIndex: Int?, val firstKey: Any?, val lastIndex: Int?, val lastKey: Any?)

internal fun LazyGridState.viewport(): GridViewport {
    val visible = layoutInfo.visibleItemsInfo
    val first = visible.firstOrNull()
    val last = visible.lastOrNull()
    return GridViewport(first?.index, first?.key, last?.index, last?.key)
}

// Do not even observe layout changes during a fling. Null resets the comparison so a
// reversal ending on the same row still refreshes its window when scrolling stops.
internal fun LazyGridState.settledViewports(): Flow<GridViewport> =
    snapshotFlow { if (isScrollInProgress) null else viewport() }.filterNotNull()
