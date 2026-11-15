package com.allen.televault.feature.photos

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The grid owns the whole viewport, including swipes along either edge. */
@Composable
internal fun PhotosTimelineGrid(
    state: LazyGridState,
    columns: GridCells,
    modifier: Modifier = Modifier,
    gridModifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(3.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(3.dp),
    content: LazyGridScope.() -> Unit,
) {
    com.allen.televault.core.common.TrackScrolling(state)
    Box(modifier) {
        LazyVerticalGrid(
            state = state, columns = columns, modifier = gridModifier.fillMaxSize(),
            contentPadding = contentPadding, horizontalArrangement = horizontalArrangement,
            verticalArrangement = verticalArrangement, content = content,
        )
        GalleryScrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(20.dp).padding(vertical = 4.dp))
    }
}

@Composable
private fun GalleryScrollbar(state: LazyGridState, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state, dragging) {
        snapshotFlow { state.isScrollInProgress }.collectLatest { scrolling ->
            if (scrolling || dragging) visible = true
            else { delay(900); visible = false }
        }
    }
    val alpha = animateFloatAsState(if (visible || dragging) 1f else .28f, label = "Gallery scrollbar fade")
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val thumbColor = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val trackHeight = constraints.maxHeight.toFloat()
        val thumbHeight = with(density) { 48.dp.toPx() }.coerceAtMost(trackHeight)
        val travel = (trackHeight - thumbHeight).coerceAtLeast(0f)
        fun thumbTop(): Float {
            val info = state.layoutInfo
            val remaining = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(1)
            return travel * (state.firstVisibleItemIndex.toFloat() / remaining).coerceIn(0f, 1f)
        }
        // The decorative track has no pointer handler. Touches pass through to the grid.
        Canvas(Modifier.fillMaxSize()) {
            val width = 2.dp.toPx()
            drawRoundRect(trackColor.copy(alpha = .45f * alpha.value),
                Offset((size.width - width) / 2, 0f), androidx.compose.ui.geometry.Size(width, size.height), CornerRadius(width / 2))
        }
        Canvas(Modifier
            // Read scroll position during placement, not composition, on each frame.
            .offset { IntOffset(0, thumbTop().roundToInt()) }
            .fillMaxWidth().height(48.dp)
            .semantics { contentDescription = "Scroll photo timeline" }
            .pointerInput(state, trackHeight, thumbHeight) {
                coroutineScope {
                    var move: Job? = null
                    var dragTop = 0f
                    detectDragGestures(
                        onDragStart = { dragging = true; dragTop = thumbTop() },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false; move?.cancel() },
                        onDrag = { change, amount ->
                            change.consume()
                            dragTop = (dragTop + amount.y).coerceIn(0f, travel)
                            val info = state.layoutInfo
                            val remaining = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(0)
                            val target = (remaining * (dragTop / travel.coerceAtLeast(1f))).roundToInt()
                            move?.cancel()
                            move = launch { state.scrollToItem(target) }
                        },
                    )
                }
            }) {
            val width = 8.dp.toPx()
            drawRoundRect(thumbColor.copy(alpha = (if (dragging) .95f else .72f) * alpha.value),
                Offset((size.width - width) / 2, 0f), androidx.compose.ui.geometry.Size(width, size.height), CornerRadius(width / 2))
        }
    }
}
