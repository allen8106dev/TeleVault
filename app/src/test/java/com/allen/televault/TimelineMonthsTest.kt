package com.allen.televault

import com.allen.televault.feature.photos.TimelineMonths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineMonthsTest {
    private val months = TimelineMonths(listOf(
        "January 2026" to listOf(1, 2),
        "December 2025" to listOf(3),
        "June 2023" to listOf(4, 5, 6),
    ))

    @Test fun headersAndPhotosResolveInEitherDirectionWithoutLayout() {
        val labels = listOf("January 2026", "December 2025", "June 2023")
        for (i in listOf(0, 8, 3, 4, 5, 1, 2, 7, 6)) {
            val expected = labels[when (i) { in 0..2 -> 0; in 3..4 -> 1; else -> 2 }]
            assertEquals(expected, months.labelAt(i, false))
            assertEquals(expected, months.labelAt(i + 1, true))
        }
        assertEquals(labels.first(), months.labelAt(0, true))
    }

    @Test fun changingLibrarySizeKeepsAValidEndpointOrNoDateForAnEmptyGrid() {
        assertNull(TimelineMonths(emptyList()).labelAt(0, false))
        assertEquals("June 2023", months.labelAt(900, true))
        assertEquals("January 2026", months.labelAt(-1, false))
    }
}
