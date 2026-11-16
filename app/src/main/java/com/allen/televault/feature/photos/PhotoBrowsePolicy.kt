package com.allen.televault.feature.photos

internal object PhotoBrowsePolicy {
    fun nextZoom(mode: Int, zoom: Float): Int = when {
        zoom > 1.18f -> (mode + 1).coerceAtMost(2)
        zoom < .84f -> (mode - 1).coerceAtLeast(0)
        else -> mode
    }
    fun columns(mode: Int) = when (mode) { 0 -> 4; 1 -> 3; else -> 2 }
    fun screenshot(name: String, album: String = ""): Boolean {
        val text = "$name $album".lowercase(java.util.Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "")
        return "screenshot" in text || "screencapture" in text
    }
    fun percent(done: Int, total: Int): Int? = if (total > 0)
        (done.toLong().coerceIn(0, total.toLong()) * 100 / total).toInt() else null
}
