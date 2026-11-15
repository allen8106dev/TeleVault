package com.allen.televault.feature.photos

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Small software preview works on API 26+, without blurring/decoding the original on the UI thread. */
internal object LoadingPreviewBlur : Transformation() {
    override val cacheKey = "media-loading-blur-v1"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap = withContext(Dispatchers.Default) {
        val scale = 64f / max(input.width, input.height).coerceAtLeast(1)
        val width = (input.width * scale).roundToInt().coerceAtLeast(1)
        val height = (input.height * scale).roundToInt().coerceAtLeast(1)
        val software = if (input.config == Bitmap.Config.HARDWARE) checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false)) else input
        val small = Bitmap.createScaledBitmap(software, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== software) small.recycle()
        if (software !== input) software.recycle()
        val blurred = IntArray(pixels.size)
        for (y in 0 until height) for (x in 0 until width) {
            var red = 0; var green = 0; var blue = 0; var count = 0
            for (dy in -4..4) for (dx in -4..4) {
                val pixel = pixels[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)]
                red += pixel shr 16 and 255; green += pixel shr 8 and 255; blue += pixel and 255; count++
            }
            blurred[y * width + x] = (255 shl 24) or ((red / count) shl 16) or ((green / count) shl 8) or (blue / count)
        }
        Bitmap.createBitmap(blurred, width, height, Bitmap.Config.ARGB_8888)
    }
}
