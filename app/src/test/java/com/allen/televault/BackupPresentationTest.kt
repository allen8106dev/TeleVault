package com.allen.televault

import com.allen.televault.data.local.TransferEntity
import com.allen.televault.data.repository.BackupCooldown
import com.allen.televault.feature.backup.BackupControlAction
import com.allen.televault.feature.backup.BackupPresentation
import com.allen.televault.feature.backup.BackupTransferItem
import org.junit.Assert.*
import org.junit.Test

class BackupPresentationTest {
    @Test fun automaticBackupToggleIsScopedToTheCurrentAccountAndDestination() {
        val configured = com.allen.televault.data.preferences.BackupPreferences(enabled = true, account = 7, chat = 70)
        assertTrue(BackupPresentation.enabledForCurrentStorage(configured, 7, 70))
        assertFalse(BackupPresentation.enabledForCurrentStorage(configured, 8, 70))
        assertFalse(BackupPresentation.enabledForCurrentStorage(configured, 7, 71))
        assertFalse(BackupPresentation.enabledForCurrentStorage(configured, 7, null))
        assertFalse(BackupPresentation.enabledForCurrentStorage(configured.copy(enabled = false), 7, 70))
        assertFalse(BackupPresentation.configuredForCurrentStorage(configured, 0, 70))
    }

    @Test fun cooldownVisibilityRequiresCurrentAccountAndFuturePersistedDeadline() {
        val active = BackupCooldown.encode(60, wallNow = 1_000, elapsedNow = 5_000, bootCount = 1)
        assertTrue(BackupPresentation.cooldownVisible(7, 7, active, 60_000))
        assertFalse(BackupCooldown.canSend(nowMillis = 1_000, cooldownUntilMillis = 61_000))
        assertFalse(BackupPresentation.cooldownVisible(8, 7, active, 60_000))
        assertFalse(BackupPresentation.cooldownVisible(7, 7, active, 0))
        assertFalse(BackupPresentation.cooldownVisible(7, 7, null, null))
        assertFalse(BackupPresentation.cooldownVisible(7, 7, "unknown", null))
        assertFalse(BackupPresentation.cooldownVisible(7, 7, "malformed", null))
        assertFalse(BackupPresentation.cooldownVisible(0, 0, active, 60_000))
    }

    @Test fun pauseResumeControlFollowsScopedPreferenceAndRealQueueState() {
        assertEquals(BackupControlAction.PAUSE, BackupPresentation.controlAction(true, false, pending = 1, uploading = 0))
        assertEquals(BackupControlAction.RESUME, BackupPresentation.controlAction(true, true, pending = 1, uploading = 0))
        assertEquals(BackupControlAction.RESUME, BackupPresentation.controlAction(true, true, pending = 0, uploading = 1))
        assertNull(BackupPresentation.controlAction(true, true, pending = 0, uploading = 0))
        assertNull(BackupPresentation.controlAction(false, false, pending = 1, uploading = 0))
    }

    @Test fun pauseAndResumeActionsSetTheCorrectPausedPreference() {
        assertTrue(BackupPresentation.pausedAfter(BackupControlAction.PAUSE))
        assertFalse(BackupPresentation.pausedAfter(BackupControlAction.RESUME))
    }

    @Test fun etaUsesOutstandingFilesAndMeasuredFilesPerMinute() {
        assertNull(BackupPresentation.etaLabel(0, 5))
        assertEquals("Calculating…", BackupPresentation.etaLabel(4, 0))
        assertEquals("<1 min", BackupPresentation.etaLabel(1, 120))
        assertEquals("3 min", BackupPresentation.etaLabel(3, 1))
        assertEquals("1 hr 30 min", BackupPresentation.etaLabel(90, 1))
    }

    @Test fun currentFileIsShownDuringPreparationUploadAndVerification() {
        val preparing = upload("PREPARING")
        val uploading = upload("UPLOADING")
        val verifying = upload("VERIFYING")
        assertEquals("Preparing: IMG_42.jpg", BackupPresentation.currentFileLabel(preparing))
        assertEquals("Backing up: IMG_42.jpg", BackupPresentation.currentFileLabel(uploading))
        assertEquals("Verifying: IMG_42.jpg", BackupPresentation.currentFileLabel(verifying))
        assertNull(BackupPresentation.currentUpload(listOf(upload("QUEUED"))))
    }

    @Test fun currentFileProgressTracksOnlyActiveUploadAndStaysBounded() {
        assertEquals(0.5f, BackupPresentation.currentFileProgress(upload("UPLOADING", transferred = 50, total = 100))!!, 0.001f)
        assertEquals(1f, BackupPresentation.currentFileProgress(upload("UPLOADING", transferred = 200, total = 100))!!, 0.001f)
        assertNull(BackupPresentation.currentFileProgress(upload("PREPARING", transferred = 50, total = 100)))
        assertNull(BackupPresentation.currentFileProgress(upload("UPLOADING", transferred = 50, total = 0)))
    }

    private fun upload(state: String, transferred: Long = 0, total: Long = 0) = BackupTransferItem(
        id = state, accountId = 7, chatId = -100, direction = "UPLOAD", state = state, name = "IMG_42.jpg",
        sourceUri = "", mimeType = "image/jpeg", transferredBytes = transferred, totalBytes = total,
        cloudKey = null, sha256 = null, pendingMessageId = null, createdAt = 0, error = null, originalCreatedAt = 0,
    )
}
