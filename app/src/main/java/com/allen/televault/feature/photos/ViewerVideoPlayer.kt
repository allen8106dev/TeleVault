package com.allen.televault.feature.photos

import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import java.io.File

@OptIn(UnstableApi::class)
@Composable
internal fun ViewerVideoPlayer(source: String, mediaKey: String, controlsVisible: Boolean, onToggleControls: () -> Unit,
    loadingPreview: @Composable () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var savedPosition by rememberSaveable(mediaKey) { mutableLongStateOf(0) }
    val player = remember(source) { ExoPlayer.Builder(context).build() }
    var ready by remember(player) { mutableStateOf(false) }
    var error by remember(player) { mutableStateOf(false) }
    var playing by remember(player) { mutableStateOf(true) }
    var duration by remember(player) { mutableLongStateOf(0) }
    var position by remember(player) { mutableLongStateOf(savedPosition) }
    var scrubbing by remember(player) { mutableStateOf(false) }
    var resumeAfterSeek by remember(player) { mutableStateOf(false) }
    var ratio by remember(player) { mutableFloatStateOf(16f / 9) }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { ready = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(playbackState: Int) { duration = player.duration.coerceAtLeast(0) }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
            override fun onPlayerError(failure: PlaybackException) { error = true }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) { savedPosition = player.currentPosition; player.pause() }
        }
        player.addListener(listener); lifecycle.addObserver(observer)
        val uri = if (source.startsWith("content:") || source.startsWith("file:")) Uri.parse(source) else Uri.fromFile(File(source))
        player.setMediaItem(MediaItem.fromUri(uri)); player.seekTo(savedPosition); player.prepare(); player.playWhenReady = true
        onDispose {
            savedPosition = player.currentPosition
            player.removeListener(listener); lifecycle.removeObserver(observer); player.release()
        }
    }
    LaunchedEffect(player, playing, scrubbing) {
        if (scrubbing) return@LaunchedEffect
        do {
            position = player.currentPosition.coerceAtLeast(0)
            delay(200)
        } while (playing)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = minOf(maxWidth, maxHeight * ratio)
        VideoPlayerSurface(ready, if (error) "This video could not be played on this device." else null, loadingPreview) {
            AndroidView(factory = { TextureView(it).apply { player.setVideoTextureView(this) } },
                modifier = Modifier.width(width).height(width / ratio).align(Alignment.Center).testTag("shared-video-player"))
        }
        val toggle by rememberUpdatedState(onToggleControls)
        Box(Modifier.fillMaxSize().pointerInput(player) { detectTapGestures { toggle() } })
        if (controlsVisible && ready && !error) Surface(Modifier.align(Alignment.BottomCenter)
            .padding(bottom = 76.dp).fillMaxWidth(), color = Color.Black.copy(alpha = .65f), contentColor = Color.White) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (player.isPlaying) player.pause() else { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); player.play() }
                }) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play") }
                Text(playbackTime(position), style = MaterialTheme.typography.labelMedium)
                Slider(value = position.toFloat().coerceIn(0f, duration.toFloat().coerceAtLeast(1f)),
                    valueRange = 0f..duration.toFloat().coerceAtLeast(1f), enabled = duration > 0,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    onValueChange = {
                        if (!scrubbing) { resumeAfterSeek = player.isPlaying; player.pause(); scrubbing = true }
                        position = it.toLong()
                    }, onValueChangeFinished = {
                        player.seekTo(position)
                        scrubbing = false
                        if (resumeAfterSeek) player.play()
                    })
                Text(playbackTime(duration), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

internal fun playbackTime(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    return if (total >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, total / 3600, total / 60 % 60, total % 60)
    else "%d:%02d".format(java.util.Locale.ROOT, total / 60, total % 60)
}
