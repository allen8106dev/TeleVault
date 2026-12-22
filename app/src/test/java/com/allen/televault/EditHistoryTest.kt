package com.allen.televault

import com.allen.televault.domain.media.*
import org.junit.Assert.*
import org.junit.Test

class EditHistoryTest {
    @Test fun longDragAndSecondGestureUndoIndependentlyAndCanBeRedone() {
        val history = EditHistory()
        val original = MediaEdits()
        var current = original
        repeat(100) { i ->
            history.record(current, continuous = true)
            current = current.copy(brightness = (i + 1) / 200f)
        }
        history.finishGesture()
        val adjusted = current
        history.record(adjusted, continuous = true)
        val cropped = adjusted.copy(crop = MediaCrop(.1f, .1f, .9f, .9f))
        assertEquals(adjusted, history.undo(cropped))
        assertEquals(original, history.undo(adjusted))
        assertFalse(history.canUndo)
        assertEquals(adjusted, history.redo(original))
        assertEquals(cropped, history.redo(adjusted))
        assertFalse(history.canRedo)
    }
    @Test fun discreteActionAfterUndoDropsTheAbandonedBranch() {
        val history = EditHistory()
        val start = MediaEdits(endMs = 1400)
        history.record(start, continuous = true)
        assertEquals(start, history.undo(start.copy(startMs = 500)))
        history.record(start, continuous = false)
        assertNull(history.redo(start.copy(muted = true)))
        assertEquals(start, history.undo(start.copy(muted = true)))
    }
}
