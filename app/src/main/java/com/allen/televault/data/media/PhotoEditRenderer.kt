package com.allen.televault.data.media

import android.graphics.*
import android.media.ExifInterface
import com.allen.televault.domain.media.MediaEdits
import java.io.File

internal object PhotoEditRenderer {
    /** EXIF orientation is applied once; saved copies have upright pixels and no stale orientation. */
    fun decode(file: File, maximumSide: Int? = null): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "This image format cannot be edited." }
        if (maximumSide == null) require(bounds.outWidth.toLong() * bounds.outHeight * 8 <=
            minOf(Runtime.getRuntime().maxMemory() / 2, 256L * 1024 * 1024)) {
            "This image is too large to edit at full resolution on this device."
        }
        var sample = 1
        if (maximumSide != null) while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maximumSide * 2) sample *= 2
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888
        })) { "This image could not be decoded." }
        val matrix = Matrix().apply {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                2 -> setScale(-1f, 1f); 3 -> setRotate(180f); 4 -> setScale(1f, -1f)
                5 -> { setRotate(90f); postScale(-1f, 1f) }; 6 -> setRotate(90f)
                7 -> { setRotate(-90f); postScale(-1f, 1f) }; 8 -> setRotate(-90f)
            }
        }
        if (matrix.isIdentity) return bitmap
        return try { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            .also { if (it !== bitmap) bitmap.recycle() } }
        catch (error: Throwable) { bitmap.recycle(); throw error }
    }

    /** A single destination allocation applies rotation/flip/crop/color without intermediate full images. */
    fun render(source: Bitmap, edits: MediaEdits): Bitmap {
        val rotatedW = if (edits.turns % 2 == 0) source.width else source.height
        val rotatedH = if (edits.turns % 2 == 0) source.height else source.width
        val crop = edits.crop.pixels(rotatedW, rotatedH)
        val out = Bitmap.createBitmap(crop[2] - crop[0], crop[3] - crop[1], Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(out), source, edits, out.width.toFloat(), out.height.toFloat(), paint(edits))
            return out
        } catch (error: Throwable) { out.recycle(); throw error }
    }

    fun paint(edits: MediaEdits) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix(edits.colorMatrix()))
    }

    /** The editor draws onto the existing display canvas. Export uses identical transforms. */
    fun draw(canvas: Canvas, source: Bitmap, edits: MediaEdits, width: Float, height: Float, paint: Paint) {
        val rotatedW = if (edits.turns % 2 == 0) source.width else source.height
        val rotatedH = if (edits.turns % 2 == 0) source.height else source.width
        val crop = edits.crop.pixels(rotatedW, rotatedH)
        val w = (crop[2] - crop[0]).toFloat()
        val h = (crop[3] - crop[1]).toFloat()
        val scale = minOf(width / w, height / h)
        val save = canvas.save()
        try {
            canvas.translate((width - w * scale) / 2, (height - h * scale) / 2)
            canvas.scale(scale, scale)
            canvas.clipRect(0f, 0f, w, h)
            canvas.translate(-crop[0].toFloat(), -crop[1].toFloat())
            if (edits.flip) { canvas.translate(rotatedW.toFloat(), 0f); canvas.scale(-1f, 1f) }
            when (edits.turns) {
                1 -> { canvas.translate(rotatedW.toFloat(), 0f); canvas.rotate(90f) }
                2 -> { canvas.translate(rotatedW.toFloat(), rotatedH.toFloat()); canvas.rotate(180f) }
                3 -> { canvas.translate(0f, rotatedH.toFloat()); canvas.rotate(270f) }
            }
            // Explicit source/destination geometry also avoids density scaling on the UI canvas.
            canvas.drawBitmap(source, null, Rect(0, 0, source.width, source.height), paint)
        } finally { canvas.restoreToCount(save) }
    }
}
