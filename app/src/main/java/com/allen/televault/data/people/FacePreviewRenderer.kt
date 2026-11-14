package com.allen.televault.data.people

import android.content.Context
import android.graphics.*
import android.media.ExifInterface
import androidx.core.net.toUri
import com.allen.televault.domain.people.FaceCoverGeometry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.math.floor

/** Decode only the face region at original resolution, rather than enlarging a gallery thumbnail. */
class FacePreviewRenderer @Inject constructor(@param:ApplicationContext private val context: Context) {
    internal fun render(uri: String, x: Float, y: Float, width: Float, height: Float, fallback: Bitmap? = null): ByteArray? {
        val region = runCatching {
            val source = uri.toUri()
            val orientation = runCatching { context.contentResolver.openInputStream(source)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
            val bounds = FaceCoverGeometry.rawBounds(x, y, width, height, orientation)
            context.contentResolver.openInputStream(source)?.use { input ->
                @Suppress("DEPRECATION")
                val decoder = requireNotNull(BitmapRegionDecoder.newInstance(input, false))
                try {
                    val rect = Rect(floor(bounds.left * decoder.width).toInt(), floor(bounds.top * decoder.height).toInt(),
                        ceil(bounds.right * decoder.width).toInt().coerceAtMost(decoder.width), ceil(bounds.bottom * decoder.height).toInt().coerceAtMost(decoder.height))
                    var sample = 1
                    while (maxOf(rect.width(), rect.height()) / (sample * 2) >= 512) sample *= 2
                    val raw = requireNotNull(decoder.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sample }))
                    try { Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, orientationMatrix(orientation), true)
                        .also { if (it !== raw) raw.recycle() } }
                    catch (error: Exception) { raw.recycle(); throw error }
                } finally { decoder.recycle() }
            }
        }.getOrNull() ?: fallback?.let { image ->
            runCatching {
                val b = FaceCoverGeometry.rawBounds(x, y, width, height, 1)
                val left = floor(b.left * image.width).toInt(); val top = floor(b.top * image.height).toInt()
                Bitmap.createBitmap(image, left, top,
                    (ceil(b.right * image.width).toInt() - left).coerceAtMost(image.width - left),
                    (ceil(b.bottom * image.height).toInt() - top).coerceAtMost(image.height - top))
            }.getOrNull()
        } ?: return null
        return try {
            val scale = minOf(1f, 512f / maxOf(region.width, region.height))
            val sized = Bitmap.createScaledBitmap(region, maxOf(1, (region.width * scale).toInt()), maxOf(1, (region.height * scale).toInt()), true)
            try { ByteArrayOutputStream().use { out ->
                check(sized.compress(Bitmap.CompressFormat.JPEG, 92, out))
                out.toByteArray().takeIf { it.size <= 524288 }
            } } finally { if (sized !== region) sized.recycle() }
        } finally { if (region !== fallback) region.recycle() }
    }

    private fun orientationMatrix(orientation: Int) = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
}
