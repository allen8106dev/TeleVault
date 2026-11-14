package com.allen.televault

import com.allen.televault.feature.photos.PhotoDiscovery
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PhotoDiscoveryTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun timestamp(date: String) = LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test fun memoriesRequireSameDayAndMonthInAnEarlierYear() {
        val today = LocalDate.parse("2026-11-14")
        assertEquals(2024, PhotoDiscovery.memoryYear(timestamp("2024-11-14"), today, zone))
        listOf("2026-11-14", "2027-11-14", "2024-11-13", "2024-10-14").forEach {
            assertNull(PhotoDiscovery.memoryYear(timestamp(it), today, zone))
        }
        assertNull(PhotoDiscovery.memoryYear(0, today, zone))
    }

    @Test fun memoriesRespectLocalDayRatherThanUtcDay() {
        val instant = java.time.Instant.parse("2024-11-13T20:00:00Z").toEpochMilli()
        val today = LocalDate.parse("2026-11-14")
        assertEquals(2024, PhotoDiscovery.memoryYear(instant, today, zone))
        assertNull(PhotoDiscovery.memoryYear(instant, today, ZoneId.of("UTC")))
    }

    @Test fun leapDayDoesNotBecomeAMarchMemory() {
        assertNull(PhotoDiscovery.memoryYear(timestamp("2024-02-29"), LocalDate.parse("2026-03-01"), zone))
        assertEquals(2024, PhotoDiscovery.memoryYear(timestamp("2024-02-29"), LocalDate.parse("2028-02-29"), zone))
    }

    @Test fun searchCombinesFilenameDateAndMediaTypeWithoutReadingImageBytes() {
        val date = timestamp("2024-11-14")
        assertTrue(PhotoDiscovery.matches("Holiday.JPG", date, false, " holiday 2024 photo ", zone))
        assertTrue(PhotoDiscovery.matches("Holiday.JPG", date, false, "2024-11-14", zone))
        assertFalse(PhotoDiscovery.matches("Holiday.JPG", date, false, "video", zone))
        assertFalse(PhotoDiscovery.matches("Holiday.JPG", date, false, "2025", zone))
        assertTrue(PhotoDiscovery.matches("clip.mp4", date, true, "video 2024", zone))
    }
}
