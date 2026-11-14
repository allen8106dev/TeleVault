package com.allen.televault.feature.photos

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Uses existing metadata only. No image bytes or biometric data are read. */
internal object PhotoDiscovery {
    fun matches(name: String, timestamp: Long, video: Boolean, query: String, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (query.isBlank()) return true
        val date = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        val searchable = "$name ${date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.getDefault()))} $date ${if (video) "video" else "photo image"}"
        return query.trim().split(Regex("\\s+")).all { searchable.contains(it, ignoreCase = true) }
    }

    fun memoryYear(timestamp: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Int? {
        if (timestamp <= 0) return null
        val date = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        return date.year.takeIf { date.year < today.year && date.month == today.month && date.dayOfMonth == today.dayOfMonth }
    }
}
