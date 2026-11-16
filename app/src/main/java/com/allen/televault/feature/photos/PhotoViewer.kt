package com.allen.televault.feature.photos

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import android.widget.VideoView
import android.widget.MediaController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.MediaViewState
import com.allen.televault.feature.home.forViewer
import com.allen.televault.feature.home.readyPathFor
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.gif.repeatCount
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.allen.televault.feature.home.VaultViewModel
import androidx.core.content.FileProvider
import java.io.File

@Composable
internal fun PhotoViewer(items: List<GalleryItem>, initial: Int, vm: VaultViewModel, onDismiss: () -> Unit, onDownload: (CloudFileEntity) -> Unit, onBackup: (String) -> Unit) {
    // Keep pager count, keys and content on the same immutable snapshot. A gallery
    // refresh after Save copy must not change one while a previous layout reads another.
    val pages = remember { items.toList() }
    if (pages.isEmpty()) return
    val pager = rememberPagerState(initialPage = initial.coerceIn(0, pages.lastIndex)) { pages.size }
    // Byte progress belongs to transfer screens. Only viewer phases/results update this surface.
    val viewing by remember(vm) { vm.viewing.map { it.forViewer() }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = MediaViewState())
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    val matches by vm.galleryContentMatches.collectAsStateWithLifecycle()
    val selected = pages[pager.currentPage.coerceAtMost(pages.lastIndex)]
    val editor = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) vm.loadDevicePhotos()
    }
    val context = LocalContext.current
    var shareRequest by remember(selected.key) { mutableIntStateOf(0) }
    var shareTarget by remember(selected.key) { mutableStateOf<android.content.ComponentName?>(null) }
    var details by remember(selected.key) { mutableStateOf(false) }
    var drag by remember(selected.key) { mutableFloatStateOf(0f) }
    var sharingPanel by remember(selected.key) { mutableStateOf(false) }
    var settling by remember { mutableStateOf(false) }
    var viewerHeight by remember { mutableFloatStateOf(1000f) }
    val gestureScope = rememberCoroutineScope()
    val shareHeight = with(LocalDensity.current) { 220.dp.toPx() }
    fun settle(target: Float, close: Boolean = false) {
        gestureScope.launch {
            settling = true
            try {
                animate(drag, target, animationSpec = tween(210)) { value, _ -> drag = value }
                if (close) onDismiss()
            } finally { settling = false }
        }
    }
    val selectedPhoto = remember(selected.deviceUri, device, matches) {
        selected.deviceUri?.let { uri -> device.firstOrNull { it.uri == uri } ?: matches.values.firstOrNull { it.uri == uri } }
    }
    val originalReady = selected.deviceUri != null || viewing.readyPathFor(selected.cloud?.key) != null
    LaunchedEffect(selected.key) {
        // Originals remain behind the repository's size/SHA-256 verification and cache lease.
        if (selected.deviceUri == null && selected.cloud != null) vm.openMedia(selected.cloud) else vm.closeMedia()
    }
    val previews = remember(pages, pager.currentPage) {
        pages.subList((pager.currentPage.coerceIn(0, pages.lastIndex) - 1).coerceAtLeast(0), (pager.currentPage.coerceIn(0, pages.lastIndex) + 2).coerceAtMost(pages.size))
            .filter { it.deviceUri == null }.mapNotNull { it.cloud }.distinctBy { it.key }
    }
    LaunchedEffect(previews) { vm.thumbnailWindow("viewer", previews) }
    DisposableEffect(vm) { onDispose { vm.closeMedia(); vm.thumbnailWindow("viewer", emptyList()) } }
    var zoom by remember(selected.key) { mutableFloatStateOf(1f) }
    var offsetX by remember(selected.key) { mutableFloatStateOf(0f) }
    var offsetY by remember(selected.key) { mutableFloatStateOf(0f) }
    Dialog(onDismissRequest = { if (sharingPanel) { sharingPanel = false; settle(0f) } else onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            val window = (dialogView.parent as? DialogWindowProvider)?.window
            window?.setDimAmount(0f)
            onDispose { }
        }
        val dismissProgress = (drag.coerceAtLeast(0f) / viewerHeight).coerceIn(0f, 1f)
        Surface(Modifier.fillMaxSize(), color = Color(0xFF080E19).copy(alpha = 1f - dismissProgress), contentColor = Color.White) {
            Column(Modifier.safeDrawingPadding().graphicsLayer {
                translationY = drag.coerceAtLeast(0f)
                scaleX = 1f - dismissProgress * .22f; scaleY = scaleX
                alpha = 1f - dismissProgress
            }) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close photo") }
                    Text(if (originalReady) selected.name else "", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (originalReady) IconButton(onClick = { details = !details }) { Icon(Icons.Default.Info, "Media details") }
                    if (originalReady && pages.size > 1) Text("${pager.currentPage.coerceAtMost(pages.lastIndex) + 1}/${pages.size}", Modifier.padding(12.dp))
                }
                AnimatedVisibility(details) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Text(selected.name, style = MaterialTheme.typography.titleMedium)
                        Text(date(selected.createdAt))
                        Text(android.text.format.Formatter.formatFileSize(context, selected.size))
                        Text(selectedPhoto?.mimeType ?: selected.mimeType.ifBlank { if (selected.isVideo) "Video" else "Image" })
                        selectedPhoto?.album?.takeIf { it.isNotBlank() }?.let { Text(it) }
                        Text(if (selected.deviceUri != null) "On this device" else "In TeleVault")
                    }
                }
                HorizontalPager(pager, key = { pages[it].key }, userScrollEnabled = zoom <= 1f,
                    modifier = Modifier.weight(1f).graphicsLayer {
                        translationY = drag.coerceAtMost(0f) * .18f
                    }.pointerInput(selected.key, zoom <= 1f, originalReady) {
                        if (zoom > 1f) return@pointerInput
                        viewerHeight = size.height.toFloat().coerceAtLeast(1f)
                        val threshold = 72.dp.toPx()
                        detectVerticalDragGestures(onDragStart = { }, onDragCancel = { settle(if (sharingPanel) -shareHeight else 0f) },
                            onDragEnd = {
                                if (!settling) when (ViewerInteractionPolicy.swipe(drag, threshold, originalReady)) {
                                    ViewerSwipe.Close -> settle(viewerHeight, close = true)
                                    ViewerSwipe.Share -> { sharingPanel = true; settle(-shareHeight) }
                                    ViewerSwipe.None -> { sharingPanel = false; settle(0f) }
                                }
                            }, onVerticalDrag = { change, amount ->
                                change.consume()
                                if (!settling) drag = (drag + amount).coerceIn(if (originalReady) -shareHeight else 0f, viewerHeight)
                            })
                    }) { index ->
                    val item = pages[index]
                    val active = index == pager.currentPage
                    val source = item.deviceUri ?: viewing.readyPathFor(item.cloud?.key)?.let(::File)
                    val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                    val thumbnail = thumbnailFlow?.collectAsStateWithLifecycle()?.value
                    val localPhoto = remember(item.deviceUri, device, matches) {
                        item.deviceUri?.let { uri -> device.firstOrNull { it.uri == uri } ?: matches.values.firstOrNull { it.uri == uri } }
                    }
                    val preview = remember(item.deviceUri, localPhoto, thumbnail?.path) {
                        if (android.os.Build.VERSION.SDK_INT >= 29 && localPhoto != null) DeviceGridThumbnail(localPhoto)
                        else item.deviceUri ?: thumbnail?.path
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (source != null && item.isVideo && active) {
                            ViewerVideoPlayer(source.toString(), item.key,
                                loadingPreview = { MediaLoadingPreview(preview, item.name) })
                        } else if (source != null && !item.isVideo && active) {
                            val request = remember(source) { ImageRequest.Builder(context).data(source).repeatCount(-1).build() }
                            val painter = rememberAsyncImagePainter(request)
                            val painterState by painter.state.collectAsState()
                            if (painterState !is AsyncImagePainter.State.Success) MediaLoadingPreview(preview, item.name)
                            val aspect = painter.intrinsicSize.let {
                                if (it == androidx.compose.ui.geometry.Size.Unspecified) Float.NaN else it.width / it.height
                            }
                            val imageModifier = Modifier.fillMaxSize().pointerInput(item.key, active, aspect) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2 || zoom > 1f) {
                                            val pan = event.calculatePan()
                                            val next = ViewerInteractionPolicy.clamp(zoom * event.calculateZoom(),
                                                offsetX + pan.x, offsetY + pan.y, size.width.toFloat(), size.height.toFloat(), aspect)
                                            zoom = next.scale; offsetX = next.x; offsetY = next.y
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }.pointerInput(item.key, aspect) {
                                detectTapGestures(onDoubleTap = { tap ->
                                    val next = ViewerInteractionPolicy.doubleTap(zoom, tap.x, tap.y,
                                        size.width.toFloat(), size.height.toFloat(), aspect)
                                    zoom = next.scale; offsetX = next.x; offsetY = next.y
                                })
                            }.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = offsetX; translationY = offsetY }
                            Image(painter, item.name, imageModifier, contentScale = ContentScale.Fit)
                            if (painterState is AsyncImagePainter.State.Error) MediaViewerError("This image could not be displayed.") {
                                painter.restart()
                            }
                        } else {
                            MediaLoadingPreview(preview, item.name)
                            viewing.takeIf { it.key == item.cloud?.key }?.error?.let { error ->
                                MediaViewerError(error) { item.cloud?.let(vm::openMedia) }
                            }
                        }
                    }
                }
                // Reserve a stable footer so completing a download doesn't resize the image.
                Box(Modifier.fillMaxWidth().heightIn(min = 140.dp)) {
                  Column {
                  val shareProgress = (-drag / shareHeight).coerceIn(0f, 1f)
                  if (shareProgress > 0f) Box(Modifier.fillMaxWidth().height(180.dp * shareProgress).clipToBounds().graphicsLayer { alpha = shareProgress }) {
                      ViewerSharePanel(selectedPhoto?.mimeType ?: selected.mimeType.ifBlank { if (selected.isVideo) "video/*" else "image/*" },
                          onClose = { sharingPanel = false; settle(0f) }, onShare = { target -> shareTarget = target; shareRequest++ })
                  }
                  if (originalReady) Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(date(selected.createdAt), style = MaterialTheme.typography.bodySmall)
                        if (selected.deviceUri != null && selected.cloud == null)
                            TextButton(onClick = { onBackup(selected.deviceUri) }) { Text("Back up") }
                    }
                    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        key(selected.key) { PhotoViewerActions(selected, selectedPhoto, vm, onDismiss,
                            shareRequest = shareRequest, shareTarget = shareTarget, onEdit = {
                                val source = selected.deviceUri ?: viewing.readyPathFor(selected.cloud?.key)
                                if (source != null) editor.launch(com.allen.televault.feature.editor.MediaEditorActivity.intent(context,
                                    com.allen.televault.data.media.EditSource(source, selected.name, selected.isVideo,
                                        selected.cloud?.key?.takeIf { selected.deviceUri == null },
                                        selected.cloud?.accountId ?: 0, selected.cloud?.chatId ?: 0)))
                            }) }
                    }
                  }
                  }
                }
            }
        }
    }
}

/** No transfer counters or progress overlay: show a soft preview until verified media is renderable. */
@Composable
internal fun MediaLoadingPreview(model: Any?, name: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val request = remember(model, context) {
        model?.let { ImageRequest.Builder(context).data(it).size(64).allowHardware(false)
            .transformations(LoadingPreviewBlur).build() }
    }
    Box(modifier.fillMaxSize().background(Color(0xFF080E19)).testTag("media-loading-preview")
        .semantics { stateDescription = "Loading media" }) {
        if (request != null) AsyncImage(request, name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

@Composable
private fun MediaViewerError(error: String, onRetry: () -> Unit) {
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
        // The player needs an attached surface to produce its first frame.
        content()
        if (error != null || !prepared) {
            Box(Modifier.fillMaxSize().background(Color(0xFF080E19)).testTag("video-loading-overlay"), contentAlignment = Alignment.Center) {
                if (error != null) Text(error, Modifier.padding(24.dp), color = Color.White)
                else loadingPreview()
            }
        }
    }
}
