package com.allen.televault.feature.photos

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.allen.televault.core.common.TrackScrolling
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.media.EditSource
import com.allen.televault.feature.editor.MediaEditorActivity
import com.allen.televault.feature.home.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun PhotoViewer(
    items: List<GalleryItem>, initial: Int, vm: VaultViewModel, onDismiss: () -> Unit,
    onDownload: (CloudFileEntity) -> Unit, onBackup: (String) -> Unit,
) {
    // Count, keys and pages stay on one snapshot even when Save copy refreshes the library.
    val pages = remember { items.toList() }
    if (pages.isEmpty()) return
    val pager = rememberPagerState(initialPage = initial.coerceIn(0, pages.lastIndex)) { pages.size }
    TrackScrolling(pager)
    val viewing by remember(vm) { vm.viewing.map { it.forViewer() }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = MediaViewState())
    val selected = pages[pager.currentPage]
    val settled = pages[pager.settledPage]
    val editor = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) vm.loadDevicePhotos()
    }
    val context = LocalContext.current
    val screen = LocalWindowInfo.current.containerSize
    val side = displaySide(screen.width, screen.height, detail = false)
    val detailSide = displaySide(screen.width, screen.height, detail = true)
    val original = selected.deviceUri ?: viewing.readyPathFor(selected.cloud?.key)
    val ready = original != null && selected == settled
    // Sliding past a page should never start downloading its original.
    LaunchedEffect(settled.key) {
        if (settled.deviceUri == null && settled.cloud != null) vm.openMedia(settled.cloud) else vm.closeMedia()
    }
    LaunchedEffect(pager.currentPage) {
        val page = pager.currentPage
        val previews = listOfNotNull(pages[page], pages.getOrNull(page + 1), pages.getOrNull(page - 1))
            .filter { it.deviceUri == null }.mapNotNull { it.cloud }
        vm.thumbnailWindow("viewer", previews)
    }
    DisposableEffect(vm) { onDispose { vm.closeMedia(); vm.thumbnailWindow("viewer", emptyList()) } }

    val zoom = remember(selected.key, screen) { ViewerZoom() }
    var chrome by remember { mutableStateOf(true) }
    var details by remember(selected.key) { mutableStateOf(false) }
    var drag by remember(selected.key) { mutableFloatStateOf(0f) }
    var sharingPanel by remember(selected.key) { mutableStateOf(false) }
    var shareRequest by remember(selected.key) { mutableIntStateOf(0) }
    var shareTarget by remember(selected.key) { mutableStateOf<android.content.ComponentName?>(null) }
    var settling by remember { mutableStateOf(false) }
    var viewerHeight by remember { mutableFloatStateOf(1000f) }
    val gestureScope = rememberCoroutineScope()
    val shareHeight = with(LocalDensity.current) { 200.dp.toPx() }
    fun settle(target: Float, close: Boolean = false) {
        gestureScope.launch {
            settling = true
            try {
                animate(drag, target, animationSpec = tween(205)) { value, _ -> drag = value }
                if (close) onDismiss()
            } finally { settling = false }
        }
    }
    fun hideShare() { sharingPanel = false; settle(0f) }
    fun close() {
        when {
            sharingPanel -> hideShare()
            zoom.zoomed -> zoom.transform = ImageTransform()
            else -> onDismiss()
        }
    }
    val revealShare by remember(selected.key) { derivedStateOf { drag < 0f } }
    val showTools = chrome && !zoom.zoomed
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            (dialogView.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
            onDispose { }
        }
        MaterialTheme(colorScheme = darkColorScheme()) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(Modifier.fillMaxSize().onSizeChanged { viewerHeight = it.height.toFloat().coerceAtLeast(1f) }
                    .drawBehind { drawRect(Color.Black, alpha = 1f - (drag / viewerHeight).coerceIn(0f, 1f)) }
                    .safeDrawingPadding().graphicsLayer {
                        val fraction = (drag / viewerHeight).coerceIn(0f, 1f)
                        translationY = drag.coerceAtLeast(0f)
                        scaleX = 1f - fraction * .22f
                        scaleY = scaleX
                        alpha = 1f - fraction
                    }) {
                    HorizontalPager(
                        pager, key = { pages[it].key }, beyondViewportPageCount = 1,
                        userScrollEnabled = !zoom.zoomed && !sharingPanel && !settling,
                        modifier = Modifier.fillMaxSize().graphicsLayer { translationY = drag.coerceAtMost(0f) * .18f }
                            .pointerInput(selected.key, zoom.zoomed, ready) {
                                if (zoom.zoomed) return@pointerInput
                                val threshold = 72.dp.toPx()
                                detectVerticalDragGestures(
                                    onDragCancel = { if (drag != 0f && !settling) settle(if (sharingPanel) -shareHeight else 0f) },
                                    onDragEnd = {
                                        if (!settling) when (ViewerInteractionPolicy.swipe(drag, threshold, ready)) {
                                            ViewerSwipe.Close -> settle(viewerHeight, close = true)
                                            ViewerSwipe.Share -> { sharingPanel = true; settle(-shareHeight) }
                                            ViewerSwipe.None -> hideShare()
                                        }
                                    },
                                    onVerticalDrag = { change, amount ->
                                        change.consume()
                                        if (!settling) drag = (drag + amount).coerceIn(if (ready) -shareHeight else 0f, viewerHeight)
                                    },
                                )
                            },
                    ) { index ->
                        val item = pages[index]
                        val active = index == pager.currentPage
                        val source = item.deviceUri ?: viewing.readyPathFor(item.cloud?.key)?.let(::File)
                        val thumbnail = remember(item) {
                            if (item.deviceUri == null) item.cloud?.let { vm.thumbnailState(it.key) } else null
                        }?.collectAsStateWithLifecycle()?.value
                        val preview = galleryThumbnailModel(item, item.deviceUri ?: thumbnail?.path)
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            when {
                                source != null && item.isVideo && active && item == settled ->
                                    ViewerVideoPlayer(source.toString(), item.key, controlsVisible = showTools,
                                        onToggleControls = { chrome = !chrome },
                                        loadingPreview = { MediaLoadingPreview(preview, item.name) })
                                source != null && !item.isVideo && (active || !item.isGif) ->
                                    ViewerPhoto(item, source, preview, active, zoom, side, detailSide) {
                                        if (sharingPanel) hideShare() else chrome = !chrome
                                    }
                                else -> {
                                    MediaLoadingPreview(preview, item.name)
                                    viewing.takeIf { it.key == item.cloud?.key }?.error?.let { error ->
                                        MediaViewerError(error) { item.cloud?.let(vm::openMedia) }
                                    }
                                }
                            }
                        }
                    }
                    AnimatedVisibility(showTools, enter = fadeIn(tween(150)), exit = fadeOut(tween(120)),
                        modifier = Modifier.align(Alignment.TopCenter)) {
                        Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.82f), Color.Transparent)))
                            .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close photo") }
                            Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                Text(selected.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(remember(selected.createdAt) { date(selected.createdAt) }, style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(.78f))
                            }
                            if (pages.size > 1) Text("${pager.currentPage + 1} / ${pages.size}", style = MaterialTheme.typography.labelMedium)
                            IconButton(onClick = { details = true }) { Icon(Icons.Default.Info, "Media details") }
                        }
                    }
                    AnimatedVisibility(showTools && ready, enter = fadeIn(tween(150)), exit = fadeOut(tween(100)),
                        modifier = Modifier.align(Alignment.BottomCenter)) {
                        if (ready) key(selected.key) {
                            PhotoViewerActions(selected, selected.devicePhoto, vm, onDismiss,
                                shareRequest = shareRequest, shareTarget = shareTarget, onShared = { shareRequest = 0 },
                                onBackup = onBackup, onDownload = onDownload, onEdit = {
                                    val source = original ?: return@PhotoViewerActions
                                    editor.launch(MediaEditorActivity.intent(context, EditSource(source, selected.name, selected.isVideo,
                                        selected.cloud?.key?.takeIf { selected.deviceUri == null },
                                        selected.cloud?.accountId ?: 0, selected.cloud?.chatId ?: 0)))
                                })
                        }
                    }
                    if (revealShare && ready) {
                        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(200.dp)
                            .graphicsLayer { translationY = (shareHeight + drag).coerceAtLeast(0f) },
                            color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
                            ViewerSharePanel(selected.mimeType.ifBlank { if (selected.isVideo) "video/*" else "image/*" },
                                onClose = ::hideShare, onShare = { target ->
                                    chrome = true
                                    shareTarget = target
                                    shareRequest++
                                    hideShare()
                                })
                        }
                    }
                    if (details) MediaDetails(selected) { details = false }
                }
            }
        }
    }
}

@Composable
private fun MediaDetails(item: GalleryItem, onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = onClose, title = { Text("Details") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium)
            Text(date(item.createdAt))
            Text(android.text.format.Formatter.formatFileSize(context, item.size))
            Text(item.mimeType.ifBlank { if (item.isVideo) "Video" else "Image" })
            item.devicePhoto?.album?.takeIf { it.isNotBlank() }?.let { Text(it) }
            Text(item.status)
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Done") } })
}

/** Draw the same cached preview as the tile, without an extra decode or a blur pass. */
@Composable
internal fun MediaLoadingPreview(model: Any?, name: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(Color.Black).testTag("media-loading-preview")
        .semantics { stateDescription = "Loading media" }) {
        if (model != null) AsyncImage(model, name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

@Composable
internal fun MediaViewerError(error: String, onRetry: () -> Unit) {
    Column(Modifier.background(Color(0xDD080E19)).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(error, color = Color.White)
        Button(onClick = onRetry) { Text("Retry") }
    }
}

@Composable
internal fun VideoPlayerSurface(prepared: Boolean, error: String?,
    loadingPreview: @Composable () -> Unit = { MediaLoadingPreview(null, "Video") },
    content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        content()
        if (error != null || !prepared) {
            Box(Modifier.fillMaxSize().background(Color.Black).testTag("video-loading-overlay"), contentAlignment = Alignment.Center) {
                if (error != null) Text(error, Modifier.padding(24.dp), color = Color.White)
                else loadingPreview()
            }
        }
    }
}
