package com.allen.televault.feature.photos

import androidx.compose.animation.core.Animatable
import kotlinx.coroutines.launch
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics

@Composable
internal fun Modifier.photoGridPinch(mode: Int, onModeChanged: (Int) -> Unit, enabled: Boolean = true): Modifier {
    val latestMode by rememberUpdatedState(mode)
    val change by rememberUpdatedState(onModeChanged)
    return semantics {
        if (enabled) customActions = listOf(
            CustomAccessibilityAction("Larger photos") { change((latestMode + 1).coerceAtMost(2)); true },
            CustomAccessibilityAction("More photos per row") { change((latestMode - 1).coerceAtLeast(0)); true })
    }.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zoom = 1f
            var stepped = false
            var pinching = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinching = true
                    if (!stepped) {
                        zoom *= event.calculateZoom()
                        val next = PhotoBrowsePolicy.nextZoom(latestMode, zoom)
                        if (next != latestMode) { change(next); stepped = true }
                    }
                }
                // Do not turn the end of a pinch into a photo tap or a range selection.
                if (pinching) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

/** Keep the old visual tile size while the grid animates each tile into its new row. */
@Composable
internal fun LazyGridItemScope.photoTileTransition(columns: Int, aspect: Float): Modifier {
    var previousColumns by remember { mutableIntStateOf(columns) }
    var previousAspect by remember { mutableFloatStateOf(aspect) }
    // Ordinary scroll/reuse needs no animators, effects, layers or placement bookkeeping.
    if (previousColumns == columns && previousAspect == aspect) return Modifier.aspectRatio(aspect)
    val width = remember { Animatable(previousColumns.toFloat()) }
    val ratio = remember { Animatable(previousAspect) }
    LaunchedEffect(columns, aspect) {
        kotlinx.coroutines.coroutineScope {
            launch { width.animateTo(columns.toFloat(), tween(260)) }
            launch { ratio.animateTo(aspect, tween(260)) }
        }
        previousColumns = columns
        previousAspect = aspect
    }
    return Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = tween(260))
        .graphicsLayer { scaleX = columns / width.value; scaleY = scaleX }
        .aspectRatio(ratio.value)
}
