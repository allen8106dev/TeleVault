package com.allen.televault

import com.allen.televault.domain.media.*
import com.allen.televault.feature.photos.MonthHapticGate
import org.junit.Assert.*
import org.junit.Test

class MediaEditsTest {
    @Test fun cropCoordinatesAndRotationKeepOutputDimensionsValid() {
        assertArrayEquals(intArrayOf(100, 50, 300, 150), MediaCrop(.25f, .25f, .75f, .75f).pixels(400, 200))
        assertEquals(200 to 400, MediaEdits().rotate().outputSize(400, 200))
        assertEquals(400 to 200, MediaEdits().rotate().rotate().outputSize(400, 200))
        assertEquals(0, MediaEdits().rotate().rotate().rotate().rotate().turns)
        val crop = MediaCrop.centered(400, 200, 1f)
        assertEquals(200 to 200, MediaEdits(crop = crop).outputSize(400, 200))
        assertEquals(MediaCrop(), MediaEdits(crop = crop).rotate().crop)
    }
    @Test fun editsRejectInvalidGeometryAndTrimBeforeAnyExport() {
        for (create in listOf<() -> Any>({ MediaCrop(left = -.1f) }, { MediaCrop(left = .9f, right = .1f) },
            { MediaCrop(top = Float.NaN) }, { MediaEdits(startMs = -1) }, { MediaEdits(startMs = 100, endMs = 100) },
            { MediaEdits(brightness = Float.NaN) }, { MediaEdits(turns = 4) })) {
            assertThrows(IllegalArgumentException::class.java) { create() }
        }
    }
    @Test fun defaultColorsAreIdentityAndMonoRetainsLuminanceAndAlpha() {
        assertArrayEquals(floatArrayOf(1f,0f,0f,0f,0f, 0f,1f,0f,0f,0f, 0f,0f,1f,0f,0f, 0f,0f,0f,1f,0f), MediaEdits().colorMatrix(), .00001f)
        val mono = MediaEdits(filter = MediaFilter.Mono).colorMatrix()
        for (row in 1..2) for (column in 0..2) assertEquals(mono[column], mono[row * 5 + column], .00001f)
        assertEquals(1f, mono[18], 0f)
        assertTrue(MediaEdits(filter = MediaFilter.Warm).colorMatrix()[0] > MediaEdits(filter = MediaFilter.Cool).colorMatrix()[0])
    }
    @Test fun monthTicksOnlyFollowRealScrollingTransitionsAndHaveARateLimit() {
        val gate = MonthHapticGate()
        assertFalse(gate.update("May", false, 0))
        assertFalse(gate.update("May", true, 1))
        assertTrue(gate.update("April", true, 100))
        assertFalse(gate.update("April", true, 110))
        assertFalse(gate.update("March", true, 120))
        assertTrue(gate.update("February", true, 200))
        assertFalse(gate.update("January", false, 300))
        assertFalse(gate.update("January", true, 400))
        assertTrue(gate.update("February", true, 500))
        assertFalse(MonthHapticGate().update("June", true, 100))
    }
}
