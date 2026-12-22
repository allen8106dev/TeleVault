package com.allen.televault.feature.photos

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Stable
internal class ViewerZoom {
    var transform by mutableStateOf(ImageTransform())
    val zoomed by derivedStateOf { transform.scale > 1f }
    val needsDetail by derivedStateOf { transform.scale >= 1.4f }
}

@Composable
internal fun Modifier.viewerGestures(zoom: ViewerZoom, aspect: Float, onTap: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    var animation by remember(zoom) { mutableStateOf<Job?>(null) }
    val tapAction by rememberUpdatedState(onTap)
    val ratio by rememberUpdatedState(aspect)
    DisposableEffect(zoom) { onDispose { animation?.cancel() } }
    return pointerInput(zoom) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            animation?.cancel()
            var transforming = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                if (pressed >= 2 || (zoom.zoomed && pressed == 1 &&
                        (event.changes.first().position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                    transforming = true
                }
                if (transforming) {
                    val focus = event.calculateCentroid(useCurrent = false)
                    val pan = event.calculatePan()
                    if (focus.isSpecified) {
                        zoom.transform = ViewerInteractionPolicy.transform(zoom.transform, event.calculateZoom(),
                            focus.x, focus.y, pan.x, pan.y, size.width.toFloat(), size.height.toFloat(), ratio)
                    }
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }.pointerInput(zoom) {
        detectTapGestures(
            onTap = { tapAction() },
            onDoubleTap = { tap ->
                val from = zoom.transform
                val width = size.width.toFloat()
                val height = size.height.toFloat()
                val to = ViewerInteractionPolicy.doubleTap(from.scale, tap.x, tap.y, width, height, ratio)
                animation?.cancel()
                animation = scope.launch {
                    animate(0f, 1f, animationSpec = tween(230)) { t, _ ->
                        zoom.transform = ViewerInteractionPolicy.clamp(
                            from.scale + (to.scale - from.scale) * t,
                            from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t,
                            width, height, ratio)
                    }
                    zoom.transform = to
                }
            },
        )
    }
}

@Composable
internal fun ViewerPhoto(
    item: GalleryItem, source: Any, preview: Any?, active: Boolean,
    zoom: ViewerZoom, side: Int, detailSide: Int, onTap: () -> Unit,
) {
    val context = LocalContext.current
    // Give the selected page first access to the decoders. A quick swipe cancels this delay.
    var warmed by remember(item.key) { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (!active && !warmed) delay(160)
        warmed = true
    }
    if (!active && !warmed) {
        MediaLoadingPreview(preview, item.name)
        return
    }
    val display = remember(item, source, side) { item.displayRequest(context, source, side) }
    val painter = rememberAsyncImagePainter(display)
    val state by painter.state.collectAsState()
    val size = if (state is AsyncImagePainter.State.Success) painter.intrinsicSize else Size.Unspecified
    val ratio = if (size == Size.Unspecified) Float.NaN else size.width / size.height
    val gestures = if (active) Modifier.viewerGestures(zoom, ratio, onTap) else Modifier
    // Zoom and pan update only the graphics layer. Neither gesture resizes the pager or its chrome.
    Box(Modifier.fillMaxSize().then(gestures).graphicsLayer {
        val current = if (active) zoom.transform else ImageTransform()
        scaleX = current.scale
        scaleY = current.scale
        translationX = current.x
        translationY = current.y
    }) {
        if (state !is AsyncImagePainter.State.Success) MediaLoadingPreview(preview, item.name)
        var visible = painter
        if (active && zoom.needsDetail && !item.isGif && detailSide > side && state is AsyncImagePainter.State.Success) {
            // Leave the screen-sized layer in place until the sharper decode succeeds.
            var requested by remember(source) { mutableStateOf(false) }
            LaunchedEffect(source) { delay(110); requested = true }
            if (requested) {
                val detail = remember(source, detailSide) { item.displayRequest(context, source, detailSide) }
                val sharper = rememberAsyncImagePainter(detail)
                val detailState by sharper.state.collectAsState()
                if (detailState is AsyncImagePainter.State.Success) visible = sharper
            }
        }
        Image(visible, item.name, Modifier.fillMaxSize().testTag("viewer-photo"), contentScale = ContentScale.Fit)
    }
    if (active && state is AsyncImagePainter.State.Error) {
        MediaViewerError("This image could not be displayed.") { painter.restart() }
    }
}
