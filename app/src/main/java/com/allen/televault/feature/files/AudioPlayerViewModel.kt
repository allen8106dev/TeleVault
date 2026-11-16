package com.allen.televault.feature.files

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

internal data class AudioPlaybackState(
    val ready: Boolean = false,
    val buffering: Boolean = false,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val error: String? = null,
)

/** Main-thread Media3 controls; ExoPlayer handles decoding and file reads on its own threads. */
@OptIn(UnstableApi::class)
internal class AudioPlayerViewModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(AudioPlaybackState())
    val state = mutableState.asStateFlow()
    private var player: ExoPlayer? = null
    private var ticker: Job? = null

    fun prepare(verifiedPath: String) {
        close()
        try {
            val audio = ExoPlayer.Builder(getApplication<Application>())
                .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .build()
            player = audio
            audio.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { publish(player) }
                override fun onPlayerError(error: PlaybackException) {
                    mutableState.update { it.copy(playing = false, buffering = false,
                        error = "This audio could not be played. The format may not be supported on this device.") }
                }
            })
            audio.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(verifiedPath))))
            audio.prepare()
            ticker = viewModelScope.launch {
                while (isActive) { publish(audio); delay(250) }
            }
        } catch (_: Exception) {
            close()
            mutableState.value = AudioPlaybackState(error = "The audio player could not start. Close it and try again.")
        }
    }

    private fun publish(audio: Player) {
        mutableState.update { it.copy(
            ready = audio.playbackState == Player.STATE_READY || audio.playbackState == Player.STATE_ENDED,
            buffering = audio.playbackState == Player.STATE_BUFFERING,
            playing = audio.isPlaying,
            ended = audio.playbackState == Player.STATE_ENDED,
            positionMs = audio.currentPosition.coerceAtLeast(0),
            durationMs = audio.duration.coerceAtLeast(0),
            speed = audio.playbackParameters.speed,
        ) }
    }

    fun toggle() {
        val audio = player ?: return
        if (!state.value.ready || state.value.error != null) return
        when {
            audio.playbackState == Player.STATE_ENDED -> { audio.seekTo(0); audio.play() }
            audio.playWhenReady -> audio.pause()
            else -> audio.play()
        }
    }

    fun pause() { player?.pause() }

    fun seek(positionMs: Long) {
        val audio = player ?: return
        if (state.value.durationMs <= 0) return
        audio.seekTo(positionMs.coerceIn(0, state.value.durationMs))
        publish(audio)
    }

    fun skip(offsetMs: Long) { seek(state.value.positionMs + offsetMs) }

    fun speed(value: Float) {
        if (value in listOf(.75f, 1f, 1.25f, 1.5f, 2f)) player?.setPlaybackSpeed(value)
    }

    fun close() {
        ticker?.cancel(); ticker = null
        player?.release(); player = null
        mutableState.value = AudioPlaybackState()
    }

    override fun onCleared() { close() }
}
