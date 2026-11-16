package com.allen.televault.feature.photos

internal fun dragScrollFraction(y: Float, height: Float, edgeSize: Float): Float {
    if (!y.isFinite() || !height.isFinite() || height <= 0 || !edgeSize.isFinite() || edgeSize <= 0) return 0f
    val edge = minOf(edgeSize, height / 2)
    return when {
        y < edge -> -((edge - y) / edge).coerceIn(0f, 1f)
        y > height - edge -> ((y - height + edge) / edge).coerceIn(0f, 1f)
        else -> 0f
    }
}

/** Extend a contiguous range; reversing restores each item's pre-gesture selection. */
internal class DragSelectionSession(
    private val anchor: Int,
    private val keyAt: (Int) -> String,
    private val selected: (String) -> Boolean,
    private val update: (String, Boolean) -> Unit,
) {
    private val original = HashMap<Int, Boolean>()
    private var tail = anchor
    init { move(anchor) }
    fun move(index: Int) {
        val range = minOf(anchor, index)..maxOf(anchor, index)
        for (position in minOf(tail, index)..maxOf(tail, index)) {
            val key = keyAt(position)
            val wasSelected = original.getOrPut(position) { selected(key) }
            update(key, if (position in range) true else wasSelected)
        }
        tail = index
    }
}
