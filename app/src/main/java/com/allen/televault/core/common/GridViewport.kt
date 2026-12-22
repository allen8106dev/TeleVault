package com.allen.televault.core.common

import androidx.compose.foundation.lazy.grid.LazyGridState

/** Compare constant-size boundaries before allocating thumbnail/face lookup windows. */
internal data class GridViewport(val firstIndex: Int?, val firstKey: Any?, val lastIndex: Int?, val lastKey: Any?)

internal fun LazyGridState.viewport(): GridViewport {
    val visible = layoutInfo.visibleItemsInfo
    val first = visible.firstOrNull()
    val last = visible.lastOrNull()
    return GridViewport(first?.index, first?.key, last?.index, last?.key)
}
