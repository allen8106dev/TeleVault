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
