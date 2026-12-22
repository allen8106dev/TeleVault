package com.allen.televault.feature.photos

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The grip alone intercepts touches. Swipes elsewhere use the native grid fling. */
@Composable
internal fun PhotosTimelineGrid(
    state: LazyGridState,
    columns: GridCells,
    modifier: Modifier = Modifier,
    gridModifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(3.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(3.dp),
    scrubbing: MutableState<Boolean> = remember(state) { mutableStateOf(false) },
    months: TimelineMonths? = null,
    hasMemories: Boolean = false,
    content: LazyGridScope.() -> Unit,
) {
    com.allen.televault.core.common.TrackScrolling(state, scrubbing)
    Box(modifier) {
        LazyVerticalGrid(
            state = state, columns = columns, modifier = gridModifier.fillMaxSize(),
            contentPadding = contentPadding, horizontalArrangement = horizontalArrangement,
            verticalArrangement = verticalArrangement, content = content,
        )
        GalleryScrollbar(state, scrubbing, months, hasMemories)
    }
}

@Composable
private fun GalleryScrollbar(
    state: LazyGridState, scrubbing: MutableState<Boolean>, months: TimelineMonths?, hasMemories: Boolean,
) {
    val scrollable by remember(state) { derivedStateOf { state.canScrollBackward || state.canScrollForward } }
    if (!scrollable) return

    var dragging by scrubbing
    var dragIndex by remember(state) { mutableIntStateOf(0) }
    // requestScrollToItem updates the requested position before the new row is measured.
    // Use the finger's target throughout the hold, including reversals and pauses.
    val month = remember(state, months, hasMemories, scrubbing) {
        derivedStateOf { months?.labelAt(if (dragging) dragIndex else state.firstVisibleItemIndex, hasMemories) }
    }
    if (months != null) MonthScrollHaptics(state, scrubbing, month)
    var linger by remember(state) { mutableStateOf(false) }
    val showDate = dragging || linger
    var touches by remember(state) { mutableIntStateOf(0) }
    LaunchedEffect(touches, dragging) {
        if (!dragging && linger) {
            delay(850)
            linger = false
        }
    }
    val pressed by animateFloatAsState(if (dragging) 1f else 0f, tween(110), label = "Timeline grip")
    val moving by remember(state) { derivedStateOf { state.isScrollInProgress || scrubbing.value } }
    val opacity by animateFloatAsState(if (moving || showDate) 1f else .84f, label = "Timeline visibility")
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = 4.dp)) {
        val height = with(density) { 72.dp.toPx() }
        val travel = constraints.maxHeight - height
        if (travel <= 0f) return@BoxWithConstraints
        var dragTop by remember(state) { mutableFloatStateOf(0f) }
        // Read the scroll position only during placement. Keep the grab point steady even
        // when a full-width month header or a different number of photos enters the viewport.
        fun top() = if (dragging) dragTop else state.timelineFraction() * travel
        val position = Modifier.align(Alignment.TopEnd).offset { IntOffset(0, top().roundToInt()) }
        if (showDate) {
            month.value?.let { label ->
                Box(position.padding(end = 60.dp).height(72.dp), contentAlignment = Alignment.Center) {
                    Surface(shape = CircleShape, color = colors.inverseSurface, contentColor = colors.inverseOnSurface,
                        shadowElevation = 4.dp) {
                        TimelineMonthLabel(label)
                    }
                }
            }
        }
        // Only the grip owns touches. The entire edge above and below it still flings the grid.
        val percent by remember(state) { derivedStateOf { (state.timelineFraction() * 100).roundToInt() } }
        Box(position.size(56.dp, 72.dp)
            .systemGestureExclusion()
            .semantics {
                contentDescription = "Scroll photo timeline"
                progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f)
                setProgress { value ->
                    state.requestScrollToItem(state.timelineIndex(value, state.timelineExtent()))
                    true
                }
            }
            .pointerInput(state, travel) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val extent = state.timelineExtent()
                    dragTop = state.timelineFraction() * travel
                    dragIndex = state.firstVisibleItemIndex
                    dragging = true
                    touches++
                    linger = true
                    try {
                        // Catch a moving thumb on contact, without waiting for touch slop.
                        if (state.isScrollInProgress)
                            state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val delta = change.positionChange().y
                            change.consume()
                            if (delta != 0f) {
                                dragTop = (dragTop + delta).coerceIn(0f, travel)
                                val index = state.timelineIndex(dragTop / travel, extent)
                                if (index != dragIndex || dragTop == 0f && state.firstVisibleItemScrollOffset != 0) {
                                    dragIndex = index
                                    // Multiple moves before a frame coalesce into the latest request.
                                    state.requestScrollToItem(index)
                                }
                            }
                            if (!change.pressed) break
                        }
                    } finally {
                        dragging = false
                    }
                }
            }.padding(end = 6.dp), contentAlignment = Alignment.CenterEnd) {
            Surface(modifier = Modifier.size(30.dp, 50.dp).graphicsLayer {
                alpha = opacity
                scaleX = 1f + .24f * pressed
                scaleY = 1f + .12f * pressed
            }, shape = CircleShape, color = if (dragging) colors.primary else colors.surfaceContainerHigh,
                shadowElevation = 4.dp) {
                val ink = if (dragging) colors.onPrimary else colors.onSurface
                Canvas(Modifier.fillMaxSize()) {
                    val x = 5.dp.toPx()
                    val y = 4.dp.toPx()
                    for (direction in -1..1 step 2) {
                        val tip = center + Offset(0f, direction * 8.dp.toPx())
                        val base = center + Offset(0f, direction * y)
                        drawLine(ink, base - Offset(x, 0f), tip, 2.dp.toPx(), StrokeCap.Round)
                        drawLine(ink, tip, base + Offset(x, 0f), 2.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
        }
    }
}

/** Keep one opaque pill and one readable label, even if several months pass in a frame. */
@Composable
private fun TimelineMonthLabel(label: String) {
    val arrival = remember(label) { Animatable(0f) }
    LaunchedEffect(arrival) { arrival.animateTo(1f, tween(110)) }
    Text(label, Modifier.widthIn(min = 156.dp).padding(horizontal = 14.dp, vertical = 10.dp)
        .graphicsLayer {
            alpha = .82f + .18f * arrival.value
            translationY = 3.dp.toPx() * (1f - arrival.value)
        }, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge, maxLines = 1)
}

private fun LazyGridState.timelineExtent(): Int {
    val info = layoutInfo
    return (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(1)
}

private fun LazyGridState.timelineFraction(): Float = when {
    !canScrollBackward -> 0f
    !canScrollForward -> 1f
    else -> (firstVisibleItemIndex.toFloat() / timelineExtent()).coerceIn(0f, 1f)
}

private fun LazyGridState.timelineIndex(fraction: Float, extent: Int): Int {
    // The last row may be incomplete or followed by bottom padding. Let the grid clamp it.
    val last = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
    return if (fraction >= 1f) last else (fraction.coerceIn(0f, 1f) * extent).roundToInt().coerceAtMost(last)
}
