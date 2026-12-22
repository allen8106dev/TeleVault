package com.allen.televault.feature.photos

import kotlin.math.max

internal data class ImageTransform(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)
internal enum class ViewerSwipe { None, Close, Share }
internal object ViewerInteractionPolicy {
    fun clamp(scale: Float, x: Float, y: Float, width: Float, height: Float, aspect: Float): ImageTransform {
        if (width <= 0 || height <= 0) return ImageTransform()
        val zoom = if (scale.isFinite()) scale.coerceIn(1f, 5f) else 1f
        // Every return to fit should publish the same state, including the sign of zero.
        if (zoom == 1f) return ImageTransform()
        val ratio = aspect.takeIf { it.isFinite() && it > 0 } ?: (width / height)
        val fittedW = minOf(width, height * ratio)
        val fittedH = fittedW / ratio
        val maxX = max(0f, (fittedW * zoom - width) / 2)
        val maxY = max(0f, (fittedH * zoom - height) / 2)
        return ImageTransform(zoom, x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
    }
    fun doubleTap(scale: Float, tapX: Float, tapY: Float, width: Float, height: Float, aspect: Float): ImageTransform =
        if (scale > 1f) ImageTransform() else clamp(2.5f, (width / 2 - tapX) * 1.5f,
            (height / 2 - tapY) * 1.5f, width, height, aspect)

    /** Keep the same image pixel under the fingers, even at the scale limit. */
    fun transform(current: ImageTransform, factor: Float, focusX: Float, focusY: Float,
        panX: Float, panY: Float, width: Float, height: Float, aspect: Float): ImageTransform {
        if (!factor.isFinite() || factor <= 0f || !focusX.isFinite() || !focusY.isFinite() ||
            !panX.isFinite() || !panY.isFinite()) return current
        val scale = (current.scale * factor).coerceIn(1f, 5f)
        val delta = 1f - scale / current.scale
        return clamp(scale,
            current.x + panX + (focusX - width / 2 - current.x) * delta,
            current.y + panY + (focusY - height / 2 - current.y) * delta,
            width, height, aspect)
    }
    fun swipe(distance: Float, threshold: Float, ready: Boolean): ViewerSwipe = when {
        !distance.isFinite() || threshold <= 0 -> ViewerSwipe.None
        distance >= threshold -> ViewerSwipe.Close
        distance <= -threshold && ready -> ViewerSwipe.Share
        else -> ViewerSwipe.None
    }
}
