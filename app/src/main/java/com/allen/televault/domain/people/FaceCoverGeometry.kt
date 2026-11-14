package com.allen.televault.domain.people

import kotlin.math.max
import kotlin.math.min

/** Normalized coordinates after EXIF orientation -> the original encoded image. */
internal object FaceCoverGeometry {
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun rawBounds(x: Float, y: Float, width: Float, height: Float, orientation: Int): Bounds {
        require(listOf(x, y, width, height).all { it.isFinite() } && width > 0 && height > 0)
        fun raw(u: Float, v: Float): Pair<Float, Float> = when (orientation) {
            2 -> 1 - u to v
            3 -> 1 - u to 1 - v
            4 -> u to 1 - v
            5 -> v to u
            6 -> v to 1 - u
            7 -> 1 - v to 1 - u
            8 -> 1 - v to u
            else -> u to v
        }
        val a = raw(x, y); val b = raw(x + width, y + height)
        val bounds = Bounds(min(a.first, b.first).coerceIn(0f, 1f), min(a.second, b.second).coerceIn(0f, 1f),
            max(a.first, b.first).coerceIn(0f, 1f), max(a.second, b.second).coerceIn(0f, 1f))
        require(bounds.right > bounds.left && bounds.bottom > bounds.top)
        return bounds
    }
}
