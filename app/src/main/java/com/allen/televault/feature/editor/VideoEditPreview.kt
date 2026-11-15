package com.allen.televault.feature.editor

import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.allen.televault.data.media.PreparedEdit
import com.allen.televault.data.media.VideoEditExporter
import com.allen.televault.domain.media.MediaEdits
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
internal fun VideoEditPreview(media: PreparedEdit, edits: MediaEdits) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember(media.file) { ExoPlayer.Builder(context).build() }
    var playing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onPlayerError(failure: PlaybackException) { error = true; playing = false }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) { playing = false; player.pause() }
        }
        lifecycle.addObserver(observer); player.addListener(listener)
        onDispose { lifecycle.removeObserver(observer); player.removeListener(listener); player.release() }
    }
    LaunchedEffect(player, edits) {
        delay(120) // Coalesce slider changes before rebuilding a codec/effect pipeline.
        player.pause()
        player.setVideoEffects(VideoEditExporter.effects(edits))
        player.setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(media.file)).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(edits.startMs)
                .setEndPositionMs(edits.endMs ?: media.durationMs).build()).build())
        player.volume = if (edits.muted) 0f else 1f
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.prepare(); player.playWhenReady = playing
        error = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val (width, height) = edits.outputSize(media.width, media.height)
        val ratio = width.toFloat() / height
        val fittedW = minOf(maxWidth, maxHeight * ratio)
        AndroidView(factory = { TextureView(it).apply { player.setVideoTextureView(this) } },
            modifier = Modifier.width(fittedW).height(fittedW / ratio).align(Alignment.Center))
        TextButton(onClick = { playing = !playing; player.playWhenReady = playing },
            modifier = Modifier.align(Alignment.BottomCenter), enabled = !error) { Text(if (playing) "Pause preview" else "Play preview") }
        if (error) Text("Video preview unavailable on this device", Modifier.align(Alignment.Center))
    }
}
