package com.allen.televault

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.*
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.media.*
import com.allen.televault.domain.media.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Actual platform encode/decode; no production fake or fixture downloaded at runtime. */
@OptIn(UnstableApi::class)
class VideoEditingExportTest {
    @Test fun realVideoExportAppliesTrimRotationCropAndMuteWithoutChangingInput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "video-edit-test-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val picture = File(directory, "frame.jpg")
        val original = File(directory, "original.mp4")
        val edited = File(directory, "edited.mp4")
        val pixels = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            picture.outputStream().use { pixels.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            withTimeout(60_000) {
                withContext(Dispatchers.Main) {
                    val done = CompletableDeferred<Unit>()
                    val transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.complete(Unit) }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                done.completeExceptionally(exportException)
                            }
                        }).build()
                    try {
                        transformer.start(EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(picture))
                            .setImageDurationMs(2_000).build()).setFrameRate(10).build(), original.path)
                        done.await()
                    } finally { transformer.cancel() }
                }
                val before = com.allen.televault.data.repository.VerifiedMediaCache.digest(original)
                val media = PreparedEdit(EditSource(original.path, "original.mp4", true), original, pixels, 256, 128, 2_000, false)
                VideoEditExporter.export(context, media, MediaEdits(turns = 1, crop = MediaCrop(0f, 0f, 1f, .5f),
                    filter = MediaFilter.Mono, startMs = 500, endMs = 1_500, muted = true), edited) {}
                assertEquals(before, com.allen.televault.data.repository.VerifiedMediaCache.digest(original))
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(edited.path)
                    assertEquals(128, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt())
                    assertEquals(128, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt())
                    assertTrue((reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0) in 800..1_200)
                    assertNotEquals("yes", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                    val frame = requireNotNull(reader.getFrameAtTime(0))
                    try {
                        val color = frame.getPixel(frame.width / 2, frame.height / 2)
                        assertTrue(kotlin.math.abs(Color.red(color) - Color.green(color)) <= 8)
                        assertTrue(kotlin.math.abs(Color.green(color) - Color.blue(color)) <= 8)
                    } finally { frame.recycle() }
                } finally { reader.release() }
            }
        } finally {
            pixels.recycle(); picture.delete(); original.delete(); edited.delete(); directory.delete()
        }
    }
}
