package com.allen.televault

import com.allen.televault.data.local.BackupCounts
import com.allen.televault.data.repository.storageTitle
import com.allen.televault.feature.backup.BackupPresentation
import org.junit.Assert.*
import org.junit.Test

class LibraryPresentationTest {
    private val complete = BackupCounts(eligible = 10, completed = 10)
    private fun label(counts: BackupCounts, activity: String = "Scan finished.", full: Boolean = true) =
        BackupPresentation.libraryStatus(counts, activity, "", full)

    @Test fun finishedCountsDoNotHideInterruptedScansOrLimitedAccess() {
        assertEquals("Up to date", label(complete))
        assertEquals("Selected media up to date", label(complete, full = false))
        assertEquals("Backup interrupted", label(complete, "Connection failed"))
        assertEquals("Checking photos", label(complete, "Discovering accessible photos"))
        assertEquals("No new photos", label(BackupCounts()))
    }

    @Test fun pendingOrFailedItemsNeverCountAsBackedUp() {
        val partial = complete.copy(completed = 8)
        assertEquals("Backing up 8 of 10", label(partial.copy(uploading = 1, pending = 1)))
        assertEquals("2 items need attention", label(partial.copy(failed = 2)))
        assertEquals("Waiting to upload", label(partial.copy(pending = 2)))
        assertNotEquals("Up to date", label(partial))
    }

    @Test fun namedStorageRemainsDiscoverableAndRejectsInvalidNames() {
        assertEquals("TeleVault", storageTitle("  "))
        assertEquals("TeleVault", storageTitle("televault"))
        assertEquals("TeleVault - Family", storageTitle(" Family "))
        assertThrows(IllegalArgumentException::class.java) { storageTitle("a\nb") }
        assertThrows(IllegalArgumentException::class.java) { storageTitle("x".repeat(81)) }
    }
}
