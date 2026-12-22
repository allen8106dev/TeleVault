package com.allen.televault

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Animatable
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.allen.televault.data.media.PhotoEditRenderer
import com.allen.televault.domain.media.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MediaEditingTest {
    @Test fun displayCanvasFitsEditedPixelsAndClipsTheCropWithoutChangingTheSource() {
        val source = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
            setPixel(0, 0, Color.BLUE)
        }
        val edits = MediaEdits(turns = 1, flip = true, crop = MediaCrop(0f, 0f, 1f, .5f), filter = MediaFilter.Mono)
        val out = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
        try {
            PhotoEditRenderer.draw(android.graphics.Canvas(out), source, edits, 12f, 8f, PhotoEditRenderer.paint(edits))
            assertEquals(Color.TRANSPARENT, out.getPixel(0, 4))
            assertEquals(Color.TRANSPARENT, out.getPixel(11, 4))
            assertEquals(Color.red(out.getPixel(5, 4)), Color.green(out.getPixel(5, 4)))
            assertTrue(Color.red(out.getPixel(2, 0)) < Color.red(out.getPixel(6, 6)))
            assertEquals(Color.BLUE, source.getPixel(0, 0))
        } finally { source.recycle(); out.recycle() }
    }

    @Test fun closingPhotoAndVideoEditSessionsKeepsPublishedPreviewPixelsDrawable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.allen.televault.data.local.VaultDatabase::class.java).build()
        val prefs = com.allen.televault.data.preferences.VaultPreferences(context)
        val provider = java.lang.reflect.Proxy.newProxyInstance(
            com.allen.televault.domain.repository.CloudStorageProvider::class.java.classLoader,
            arrayOf(com.allen.televault.domain.repository.CloudStorageProvider::class.java)
        ) { _, method, _ -> error("Cleanup must not call the cloud: ${method.name}") } as com.allen.televault.domain.repository.CloudStorageProvider
        val vault = com.allen.televault.data.repository.VaultRepository(context, provider, db.dao(), prefs,
            com.allen.televault.data.local.DeviceMediaRepository(context))
        val editor = com.allen.televault.data.media.MediaEditingRepository(context, vault, db.dao(), prefs)
        try {
            for (video in listOf(false, true)) {
                val session = File(context.cacheDir, "edit-close-test-${java.util.UUID.randomUUID()}").apply { mkdirs() }
                val file = File(session, "input").apply { writeText("staged input") }
                val preview = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
                val destination = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
                try {
                    editor.discard(com.allen.televault.data.media.PreparedEdit(
                        com.allen.televault.data.media.EditSource("content://fixture/original", "fixture", video), file, preview, 2, 2, 1000, false))
                    assertFalse(session.exists())
                    assertFalse(preview.isRecycled)
                    // Simulate the final queued draw after the ViewModel has been cleared.
                    android.graphics.Canvas(destination).drawBitmap(preview, 0f, 0f, null)
                    assertEquals(Color.RED, destination.getPixel(0, 0))
                } finally { preview.recycle(); destination.recycle(); session.deleteRecursively() }
            }
        } finally { db.close() }
    }

    @Test fun actualPhotoRendererRotatesCropsFlipsAndKeepsTheOriginalPixels() {
        val source = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED); setPixel(0, 0, Color.BLUE); setPixel(3, 0, Color.GREEN)
        }
        val rotated = PhotoEditRenderer.render(source, MediaEdits(turns = 1))
        val flipped = PhotoEditRenderer.render(source, MediaEdits(flip = true))
        val cropped = PhotoEditRenderer.render(source, MediaEdits(crop = MediaCrop(0f, 0f, .5f, 1f)))
        try {
            assertEquals(2, rotated.width); assertEquals(4, rotated.height)
            assertEquals(Color.BLUE, rotated.getPixel(1, 0))
            assertEquals(Color.BLUE, flipped.getPixel(3, 0))
            assertEquals(2, cropped.width); assertEquals(2, cropped.height)
            assertEquals(Color.BLUE, source.getPixel(0, 0))
            assertEquals(Color.GREEN, source.getPixel(3, 0))
        } finally { source.recycle(); rotated.recycle(); flipped.recycle(); cropped.recycle() }
    }

    @Test fun actualRendererAppliesMonoWithoutFlatteningAlpha() {
        val source = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { setPixel(0, 0, Color.argb(128, 200, 50, 0)) }
        val result = PhotoEditRenderer.render(source, MediaEdits(filter = MediaFilter.Mono))
        try {
            val color = result.getPixel(0, 0)
            assertTrue(kotlin.math.abs(Color.red(color) - Color.green(color)) <= 2)
            assertTrue(kotlin.math.abs(Color.green(color) - Color.blue(color)) <= 2)
            assertEquals(128, Color.alpha(color))
        } finally { source.recycle(); result.recycle() }
    }

    @Test fun applicationImageLoaderDecodesATwoFrameGifAsAnAnimation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val hex = "47494638396101000100800000000000ffffff21ff0b4e45545343415045322e30030100000021f904000a0000002c000000000100010000020244010021f904000a0000002c00000000010001000002024c01003b"
        val fixture = File.createTempFile("animation-test-", ".gif", context.cacheDir)
        fixture.writeBytes(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        try {
            val result = SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(fixture).build())
            assertTrue(result is SuccessResult)
            val drawable = (result as SuccessResult).image.asDrawable(context.resources)
            assertTrue(drawable is Animatable)
            withContext(Dispatchers.Main) { (drawable as Animatable).start(); assertTrue(drawable.isRunning); drawable.stop() }
        } finally { fixture.delete() }
    }
}
