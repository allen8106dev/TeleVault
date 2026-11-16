package com.allen.televault

import com.allen.televault.feature.photos.DragSelectionSession
import com.allen.televault.feature.photos.playbackTime
import com.allen.televault.feature.photos.dragScrollFraction
import org.junit.Assert.*
import org.junit.Test

class DragSelectionSessionTest {
    @Test fun edgeScrollingAcceleratesAtEdgesAndStopsInTheMiddle() {
        assertEquals(-1f, dragScrollFraction(-50f, 500f, 72f), 0f)
        assertEquals(-.5f, dragScrollFraction(36f, 500f, 72f), 0f)
        assertEquals(0f, dragScrollFraction(250f, 500f, 72f), 0f)
        assertEquals(.5f, dragScrollFraction(464f, 500f, 72f), 0f)
        assertEquals(1f, dragScrollFraction(600f, 500f, 72f), 0f)
        assertEquals(0f, dragScrollFraction(Float.NaN, 500f, 72f), 0f)
        assertEquals(0f, dragScrollFraction(1f, 0f, 72f), 0f)
    }
    @Test fun draggingAcrossSkippedRowsSelectsTheWholeRangeAndReversingRestoresEarlierSelection() {
        val selected = mutableSetOf("0", "7")
        val session = DragSelectionSession(2, Int::toString, selected::contains) { key, value ->
            if (value) selected.add(key) else selected.remove(key)
        }
        session.move(8)
        assertEquals(setOf("0", "2", "3", "4", "5", "6", "7", "8"), selected)
        session.move(4)
        assertEquals(setOf("0", "2", "3", "4", "7"), selected)
        session.move(1)
        assertEquals(setOf("0", "1", "2", "7"), selected)
        session.move(2)
        assertEquals(setOf("0", "2", "7"), selected)
    }

    @Test fun playbackTimeHandlesSeekingAndHourLongVideos() {
        assertEquals("0:00", playbackTime(-1))
        assertEquals("1:05", playbackTime(65_000))
        assertEquals("1:01:05", playbackTime(3_665_000))
    }
}
