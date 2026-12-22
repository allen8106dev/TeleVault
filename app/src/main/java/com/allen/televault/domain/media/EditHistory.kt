package com.allen.televault.domain.media

/** One undo step per gesture, regardless of the number of move events or slider ticks. */
internal class EditHistory {
    private val undo = ArrayDeque<MediaEdits>()
    private val redo = ArrayDeque<MediaEdits>()
    private var adjusting = false
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun record(current: MediaEdits, continuous: Boolean) {
        if (!continuous || !adjusting) {
            undo.addLast(current)
            if (undo.size > 40) undo.removeFirst()
        }
        adjusting = continuous
        redo.clear()
    }

    fun finishGesture() { adjusting = false }

    fun undo(current: MediaEdits): MediaEdits? {
        finishGesture()
        val previous = undo.removeLastOrNull() ?: return null
        redo.addLast(current)
        return previous
    }

    fun redo(current: MediaEdits): MediaEdits? {
        finishGesture()
        val next = redo.removeLastOrNull() ?: return null
        undo.addLast(current)
        return next
    }
}
