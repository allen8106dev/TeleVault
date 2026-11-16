package com.allen.televault

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.allen.televault.feature.files.AudioPlaybackState
import com.allen.televault.feature.files.AudioPlayerViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.DataOutputStream
import java.io.File

class AudioPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun realWavPlaybackSupportsSeekSpeedPauseAndRelease() {
        compose.setContent { androidx.compose.material3.Text("Audio playback regression") }
        val application = compose.activity.application as Application
        val wav = File.createTempFile("audio-playback-", ".wav", application.cacheDir)
        // Two seconds of PCM silence: a real decodable file without network or cloud access.
        DataOutputStream(wav.outputStream()).use { out ->
            val length = 8_000 * 2 * 2
            out.writeBytes("RIFF"); out.writeInt(Integer.reverseBytes(36 + length))
            out.writeBytes("WAVEfmt "); out.writeInt(Integer.reverseBytes(16))
            out.writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            out.writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            out.writeInt(Integer.reverseBytes(8_000)); out.writeInt(Integer.reverseBytes(16_000))
            out.writeShort(java.lang.Short.reverseBytes(2.toShort()).toInt())
            out.writeShort(java.lang.Short.reverseBytes(16.toShort()).toInt())
            out.writeBytes("data"); out.writeInt(Integer.reverseBytes(length)); out.write(ByteArray(length))
        }
        val model = compose.runOnIdle { AudioPlayerViewModel(application) }
        try {
            compose.runOnIdle { model.prepare(wav.path) }
            compose.waitUntil(10_000) { model.state.value.ready || model.state.value.error != null }
            compose.runOnIdle {
                assertNull(model.state.value.error)
                assertFalse(model.state.value.playing)
                assertEquals(2_000L, model.state.value.durationMs)
                model.seek(-100); assertEquals(0L, model.state.value.positionMs)
                model.seek(1_000); assertEquals(1_000L, model.state.value.positionMs)
                model.speed(1.5f)
            }
            compose.waitUntil(5_000) { model.state.value.speed == 1.5f }
            compose.runOnIdle { model.seek(0); model.toggle() }
            compose.waitUntil(5_000) { model.state.value.playing }
            compose.runOnIdle { model.pause() }
            compose.waitUntil(5_000) { !model.state.value.playing }
            compose.runOnIdle { model.seek(Long.MAX_VALUE); assertEquals(2_000L, model.state.value.positionMs); model.toggle() }
            compose.waitUntil(5_000) { model.state.value.ended }
            compose.runOnIdle { model.toggle() }
            compose.waitUntil(5_000) { model.state.value.playing }
            compose.runOnIdle { model.close(); assertEquals(AudioPlaybackState(), model.state.value) }
        } finally {
            compose.runOnIdle { model.close() }
            wav.delete()
        }
    }
}
