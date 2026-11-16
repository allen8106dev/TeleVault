package com.allen.televault

import com.allen.televault.feature.photos.PhotoBrowsePolicy
import com.allen.televault.data.people.PeopleScanStats
import org.junit.Assert.*
import org.junit.Test

class PhotoBrowsePolicyTest {
    @Test fun pinchMovesThroughFourThreeAndNaturalColumnsAndClampsAtTheEnds() {
        var mode = 0
        assertEquals(4, PhotoBrowsePolicy.columns(mode))
        mode = PhotoBrowsePolicy.nextZoom(mode, 1.3f)
        assertEquals(3, PhotoBrowsePolicy.columns(mode))
        mode = PhotoBrowsePolicy.nextZoom(mode, 1.3f)
        assertEquals(2, PhotoBrowsePolicy.columns(mode))
        assertEquals(mode, PhotoBrowsePolicy.nextZoom(mode, 2f))
        assertEquals(mode, PhotoBrowsePolicy.nextZoom(mode, 1.03f))
        mode = PhotoBrowsePolicy.nextZoom(mode, .7f)
        assertEquals(3, PhotoBrowsePolicy.columns(mode))
        mode = PhotoBrowsePolicy.nextZoom(mode, .7f)
        assertEquals(4, PhotoBrowsePolicy.columns(mode))
        assertEquals(mode, PhotoBrowsePolicy.nextZoom(mode, .7f))
    }

    @Test fun screenshotsUseFileOrDeviceFolderMetadataWithoutClassifyingOtherImages() {
        assertTrue(PhotoBrowsePolicy.screenshot("Screenshot_2026.png"))
        assertTrue(PhotoBrowsePolicy.screenshot("IMG_1.jpg", "Screen captures"))
        assertTrue(PhotoBrowsePolicy.screenshot("screen-shot-1.jpg"))
        assertFalse(PhotoBrowsePolicy.screenshot("trip.jpg", "WhatsApp Images"))
    }

    @Test fun percentagesNeverRoundIncompleteWorkToCompleteAndUnknownTotalsStayUnknown() {
        assertNull(PhotoBrowsePolicy.percent(0, 0))
        assertEquals(99, PhotoBrowsePolicy.percent(999, 1000))
        assertEquals(100, PhotoBrowsePolicy.percent(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(62, PhotoBrowsePolicy.percent(5815, 9313))
    }

    @Test fun savedScanCountsRejectCorruptionAndCarryTheirStorageScope() {
        for (raw in listOf(null, "", "2:1:100", "-1:10:100", "1:2:0", "many:2:100"))
            assertEquals(PeopleScanStats(), PeopleScanStats.parse(raw, 7, -100))
        val stats = PeopleScanStats.parse("5:12:1000", 7, -100)
        assertEquals(41, stats.percent)
        assertEquals(7L, stats.account)
        assertEquals(-100L, stats.chat)
    }
}
