package com.allen.televault.domain.media

import kotlin.math.roundToInt

data class MediaCrop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    init {
        require(listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f })
        require(right - left >= .02f && bottom - top >= .02f)
    }
    fun pixels(width: Int, height: Int): IntArray {
        require(width > 0 && height > 0)
        val x = (left * width).roundToInt().coerceIn(0, width - 1)
        val y = (top * height).roundToInt().coerceIn(0, height - 1)
        return intArrayOf(x, y, (right * width).roundToInt().coerceIn(x + 1, width),
            (bottom * height).roundToInt().coerceIn(y + 1, height))
    }
    companion object {
        fun centered(width: Int, height: Int, aspect: Float): MediaCrop {
            require(width > 0 && height > 0 && aspect.isFinite() && aspect > 0)
            val current = width.toFloat() / height
            val w = (aspect / current).coerceIn(.03f, 1f)
            val h = (current / aspect).coerceIn(.03f, 1f)
            return MediaCrop((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
        }
    }
}

enum class MediaFilter { Original, Mono, Warm, Cool }

data class MediaEdits(val crop: MediaCrop = MediaCrop(), val turns: Int = 0, val flip: Boolean = false,
    val filter: MediaFilter = MediaFilter.Original, val brightness: Float = 0f,
    val contrast: Float = 0f, val saturation: Float = 1f,
    val startMs: Long = 0, val endMs: Long? = null, val muted: Boolean = false) {
    init {
        require(turns in 0..3 && brightness.isFinite() && brightness in -.5f.. .5f &&
            contrast.isFinite() && contrast in -.5f.. .5f && saturation.isFinite() && saturation in 0f..2f)
        require(startMs >= 0 && (endMs == null || endMs > startMs))
    }
    fun rotate() = copy(turns = (turns + 1) % 4, crop = MediaCrop())
    fun outputSize(width: Int, height: Int): Pair<Int, Int> {
        val w = if (turns % 2 == 0) width else height
        val h = if (turns % 2 == 0) height else width
        val p = crop.pixels(w, h)
        return (p[2] - p[0]) to (p[3] - p[1])
    }
    /** Android ColorMatrix coefficients; video uses the same channel gains in its RGB effect. */
    fun colorMatrix(): FloatArray {
        val s = if (filter == MediaFilter.Mono) 0f else saturation
        val gain = (1 + contrast) / (1 - contrast)
        val shift = 127.5f * (1 - gain) + brightness * 255
        val channels = when (filter) { MediaFilter.Warm -> floatArrayOf(1.1f, 1f, .9f)
            MediaFilter.Cool -> floatArrayOf(.9f, 1f, 1.1f); else -> floatArrayOf(1f, 1f, 1f) }
        val weights = floatArrayOf(.213f, .715f, .072f)
        return FloatArray(20).also { out ->
            for (row in 0..2) {
                for (col in 0..2) out[row * 5 + col] = (weights[col] * (1 - s) + if (row == col) s else 0f) * gain * channels[row]
                out[row * 5 + 4] = shift
            }
            out[18] = 1f
        }
    }
}
