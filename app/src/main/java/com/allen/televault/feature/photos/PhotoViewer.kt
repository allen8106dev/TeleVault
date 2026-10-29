package com.allen.televault.feature.photos

import android.net.Uri
import android.provider.MediaStore
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.*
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
import androidx.navigation.compose.*
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.mediaViewProgressText
import com.allen.televault.feature.home.isVideo
import com.allen.televault.feature.home.VaultViewModel
import androidx.core.content.FileProvider
import java.io.File
import java.util.Date

@Composable
internal fun PhotoViewer(items: List<GalleryItem>, initial: Int, vm: VaultViewModel, onDismiss: () -> Unit, onDownload: (CloudFileEntity) -> Unit, onBackup: (String) -> Unit) {
    if (items.isEmpty()) return
    val pager = rememberPagerState(initialPage = initial) { items.size }
    val viewing by vm.viewing.collectAsStateWithLifecycle()
    val selected = items[pager.currentPage.coerceAtMost(items.lastIndex)]
    LaunchedEffect(selected.key) {
        // Device photos are read directly. Cloud records go through the repository's size/SHA-256
        // validation even when a previously downloaded MediaStore copy is available.
        if (selected.deviceUri == null && selected.cloud != null) vm.openMedia(selected.cloud) else vm.closeMedia()
    }
    DisposableEffect(Unit) { onDispose { vm.closeMedia() } }
    var zoom by remember(pager.currentPage) { mutableFloatStateOf(1f) }
    var offsetX by remember(pager.currentPage) { mutableFloatStateOf(0f) }
    var offsetY by remember(pager.currentPage) { mutableFloatStateOf(0f) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF080E19), contentColor = Color.White) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close photo") }
                    Text(items[pager.currentPage].name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${pager.currentPage + 1}/${items.size}", Modifier.padding(12.dp))
                }
                HorizontalPager(pager, userScrollEnabled = zoom <= 1f, modifier = Modifier.weight(1f)) { index ->
                    val item = items[index]
                    val source = item.deviceUri
                        ?: viewing.takeIf { it.key == item.cloud?.key }?.path?.let(::File)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (source != null && item.isVideo && index == pager.currentPage) VideoPlayer(source.toString(), item.key)
                        else if (source != null && !item.isVideo) {
                            val painter = rememberAsyncImagePainter(source)
                            val painterState = painter.state.collectAsState().value
                            val imageModifier = Modifier.fillMaxSize().pointerInput(index, pager.currentPage) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2 || zoom > 1f) {
                                            zoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                            val pan = event.calculatePan()
                                            val xLimit = size.width * (zoom - 1) / 2
                                            val yLimit = size.height * (zoom - 1) / 2
                                            offsetX = (offsetX + pan.x).coerceIn(-xLimit, xLimit)
                                            offsetY = (offsetY + pan.y).coerceIn(-yLimit, yLimit)
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = offsetX; translationY = offsetY }
                            if (painterState is AsyncImagePainter.State.Error) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("This image preview could not be displayed.")
                                    Button(onClick = { item.cloud?.let(vm::openMedia) ?: vm.loadDevicePhotos() }) { Text("Retry") }
                                }
                            } else Image(painter, item.name, imageModifier, contentScale = ContentScale.Fit)
                        }
                        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.CloudDownload, null, Modifier.size(60.dp))
                            val error = viewing.takeIf { it.key == item.cloud?.key }?.error
                            if (error != null) {
                                Text(error, Modifier.padding(horizontal = 24.dp))
                                item.cloud?.let { file -> Button(onClick = { vm.openMedia(file) }) { Text("Retry") } }
                            } else {
                                CircularProgressIndicator()
                                Text(mediaViewProgressText(item.isVideo, viewing.copy(total = item.cloud?.size ?: viewing.total)))
                                TextButton(onClick = vm::cancelMedia) { Text("Cancel download") }
                            }
                        }
                    }
                }
                val current = items[pager.currentPage]
                Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column { Text(current.status); Text(date(current.createdAt), style = MaterialTheme.typography.bodySmall) }
                    if (current.deviceUri != null) {
                        if (current.cloud == null) FilledTonalButton(onClick = { onBackup(current.deviceUri) }) { Text("Back up") }
                    } else current.cloud?.let { file ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { vm.download(file) }) {
                                Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Download")
                            }
                            TextButton(onClick = { onDownload(file) }) { Text("Details") }
                        }
                    }
                }
            }
        }
    }
}

/** Full verified download before playback; Android's player supplies play/pause, seek and duration. */
@Composable
private fun VideoPlayer(source: String, key: String) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var position by rememberSaveable(key) { mutableIntStateOf(0) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var prepared by remember(source) { mutableStateOf(false) }
    // Resolve the video source to a URI the system media player process can read.
    // The system-process mediaserver cannot access private app file paths via file://.
    // Use FileProvider for private files (cacheDir / filesDir) so Android grants
    // the mediaserver process a temporary read permission via a content URI.
    val resolvedUri = remember(source) {
        runCatching {
            when {
                source.startsWith("content://") -> source.toUri()
                source.startsWith("file://") -> FileProvider.getUriForFile(
                    context, "${context.packageName}.files", File(Uri.parse(source).path ?: source)
                )
                else -> FileProvider.getUriForFile(context, "${context.packageName}.files", File(source))
            }
        }.getOrNull()
    }
    val player = remember(resolvedUri) { resolvedUri?.let { uri -> VideoView(context).apply {
        setMediaController(MediaController(context).also { it.setAnchorView(this) })
        setVideoURI(uri)
        setOnPreparedListener { prepared = true; seekTo(position); start() }
        setOnErrorListener { _, _, _ -> error = "This video could not be played on this device. Save a copy to open it with another player."; true }
    } } }
    if (player == null) {
        Text("This video is unavailable to the media player. Download it again or open a saved copy.")
    } else {
        DisposableEffect(player, lifecycle) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) { position = player.currentPosition; player.pause() } }
            lifecycle.addObserver(observer)
            onDispose { position = player.currentPosition; player.stopPlayback(); lifecycle.removeObserver(observer) }
        }
        VideoPlayerSurface(player, prepared, error)
    }
}

@Composable
internal fun VideoPlayerSurface(player: VideoView, prepared: Boolean, error: String?) {
    Box(Modifier.fillMaxSize()) {
        // Keep VideoView attached while preparing: its SurfaceView must exist before
        // MediaPlayer can report OnPrepared. Gating AndroidView on `prepared` deadlocks.
        AndroidView(factory = { player }, modifier = Modifier.fillMaxSize().testTag("shared-video-player"))
        if (error != null || !prepared) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                if (error != null) Text(error, Modifier.padding(24.dp))
                else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("Preparing local video playback...")
                }
            }
        }
    }
}
