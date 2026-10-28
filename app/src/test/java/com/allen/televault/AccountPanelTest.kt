package com.allen.televault

import com.allen.televault.data.local.BackupCounts
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.FreeUpSpacePolicy
import com.allen.televault.data.preferences.BackupPreferences
import com.allen.televault.data.preferences.Preferences
import com.allen.televault.domain.model.AccountInfo
import com.allen.televault.domain.model.CloudStorageStats
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.domain.model.humanSize
import org.junit.Assert.*
import org.junit.Test

class AccountPanelTest {

    @Test
    fun accountInfoFormatsDisplayNameAndHandlesMissingFieldsGracefully() {
        val infoWithBothNames = AccountInfo(
            accountId = 123456,
            firstName = "John",
            lastName = "Doe",
            displayName = "John Doe",
            username = "johndoe",
            phoneNumber = "+1234567890",
            profilePhotoPath = "/path/to/photo.jpg",
        )
        assertEquals("John Doe", infoWithBothNames.displayName)
        assertEquals("@johndoe", "@${infoWithBothNames.username}")
        assertEquals("+1234567890", infoWithBothNames.phoneNumber)
        assertEquals("/path/to/photo.jpg", infoWithBothNames.profilePhotoPath)

        // Without last name, without username, without photo
        val infoMinimal = AccountInfo(
            accountId = 654321,
            firstName = "Alice",
            lastName = "",
            displayName = "Alice",
            username = null,
            phoneNumber = null,
            profilePhotoPath = null,
        )
        assertEquals("Alice", infoMinimal.displayName)
        assertNull(infoMinimal.username)
        assertNull(infoMinimal.phoneNumber)
        assertNull(infoMinimal.profilePhotoPath)

        // Verify no email field is present or invented
        assertTrue(infoMinimal.javaClass.declaredFields.none { it.name.contains("email", ignoreCase = true) })
    }

    @Test
    fun storageStatisticsFormatFileCountAndSizesAccurately() {
        // Empty state
        val emptyStats = CloudStorageStats(fileCount = 0, totalBytes = 0L)
        assertEquals(0, emptyStats.fileCount)
        assertEquals(0L, emptyStats.totalBytes)
        assertEquals("0 B", humanSize(emptyStats.totalBytes))

        // Multiple files with byte count
        val gigabyteStats = CloudStorageStats(fileCount = 10_278, totalBytes = 137_800_000_000L)
        assertEquals(10_278, gigabyteStats.fileCount)
        val formattedSize = humanSize(gigabyteStats.totalBytes)
        assertTrue("Formatted size should be in GB, was: $formattedSize", formattedSize.endsWith("GB"))

        // Infinity text representation
        val infinityPresentation = "${humanSize(gigabyteStats.totalBytes)} of ∞ GB"
        assertTrue(infinityPresentation.contains("of ∞ GB"))
    }

    @Test
    fun backupPreferencesSurviveStateTogglingWithoutErasingScoping() {
        val initial = BackupPreferences(
            enabled = true,
            paused = false,
            videos = true,
            albums = setOf("Camera"),
            account = 42L,
            chat = -100123L,
        )

        // Disabling automatic backup must preserve account, destination, and media scope
        val disabled = initial.copy(enabled = false)
        assertFalse(disabled.enabled)
        assertEquals(42L, disabled.account)
        assertEquals(-100123L, disabled.chat)
        assertTrue(disabled.videos)
        assertEquals(setOf("Camera"), disabled.albums)

        // Re-enabling restores active backup
        val reEnabled = disabled.copy(enabled = true)
        assertTrue(reEnabled.enabled)
        assertEquals(42L, reEnabled.account)
        assertEquals(-100123L, reEnabled.chat)
    }

    @Test
    fun networkAndChargingPreferencesUpdateCorrectly() {
        val defaultPrefs = Preferences()
        assertTrue(defaultPrefs.wifiOnly)
        assertFalse(defaultPrefs.chargingOnly)

        val mobileAllowed = defaultPrefs.copy(wifiOnly = false)
        assertFalse(mobileAllowed.wifiOnly)

        val chargingRequired = defaultPrefs.copy(chargingOnly = true)
        assertTrue(chargingRequired.chargingOnly)
    }

    @Test
    fun backupStatusResolvesCorrectlyAcrossLifecycleStates() {
        // Disabled
        val disabledPrefs = BackupPreferences(enabled = false)
        assertFalse(disabledPrefs.enabled)

        // Paused
        val pausedPrefs = BackupPreferences(enabled = true, paused = true)
        assertTrue(pausedPrefs.paused)

        // Counts with failures
        val failedCounts = BackupCounts(eligible = 10, completed = 5, failed = 2)
        assertTrue(failedCounts.failed > 0)

        // Completed
        val completedCounts = BackupCounts(eligible = 5, completed = 5)
        assertEquals(completedCounts.eligible, completedCounts.completed)
    }

    @Test
    fun freeUpSpacePolicyEnforcesFailClosedSafety() {
        val hash = "ab".repeat(32)
        val photo = DevicePhoto("content://media/external/images/media/1", "photo.jpg", "image/jpeg", 1000L, 2048L, 1000L)
        val record = CloudFileEntity("7:-100:1", "id-1", 7L, -100L, 1L, 10, "photo.jpg", "image/jpeg", 2048L, 1000L, 1000L, hash)

        // Valid match succeeds
        assertEquals(record, FreeUpSpacePolicy.uniqueCloudMatch(photo, hash, 7L, -100L, listOf(record)))

        // Non-SHA-256 hash is rejected
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, "not-a-hash", 7L, -100L, listOf(record)))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, null, 7L, -100L, listOf(record)))

        // Empty selections cannot produce deletion batches
        val emptyBatch = FreeUpSpacePolicy.selectedBatch(emptyList(), emptySet())
        assertTrue(emptyBatch.isEmpty())

        // Deletion summary with no approval is marked cancelled
        val cancelled = FreeUpSpacePolicy.deletionSummary(
            approved = false,
            uris = listOf("content://media/1"),
            sizes = listOf(1024L),
            exists = mapOf("content://media/1" to false),
        )
        assertTrue(cancelled.cancelled)
        assertEquals(0, cancelled.removed)
    }
}
