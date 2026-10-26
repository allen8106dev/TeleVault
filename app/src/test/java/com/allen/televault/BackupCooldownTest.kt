package com.allen.televault

import com.allen.televault.data.repository.BackupCooldown
import org.junit.Assert.*
import org.junit.Test

class BackupCooldownTest {
    @Test fun formatsShortAndLongWaits() {
        assertEquals("04:09", BackupCooldown.formatCountdown(248_100))
        assertEquals("01:02:03", BackupCooldown.formatCountdown(3_723_000))
        assertEquals("00:01", BackupCooldown.formatCountdown(1))
    }

    @Test fun restartRecomputesRemainingFromPersistedDeadlineAndMonotonicClock() {
        val saved = BackupCooldown.encode(600, wallNow = 1_000_000, elapsedNow = 50_000, bootCount = 7)
        val deadline = requireNotNull(BackupCooldown.deadline(saved))

        // Simulate process death, wall clock jumping forward, and 90 seconds passing on the same boot.
        assertEquals(510_000, BackupCooldown.remainingMillis(deadline, 1_900_000, 140_000, 7))
    }

    @Test fun countdownExpiresAndClockChangesCannotShortenWaitOnSameBoot() {
        val deadline = requireNotNull(BackupCooldown.deadline(BackupCooldown.encode(30, 100_000, 20_000, 2)))
        assertEquals(0, BackupCooldown.remainingMillis(deadline, 130_000, 50_000, 2))
        // A forward wall-clock jump cannot move the deadline ahead of elapsed time.
        assertEquals(20_000, BackupCooldown.remainingMillis(deadline, 999_000, 30_000, 2))
    }

    @Test fun rebootRebasesConservativelyAndCooldownExtensionUsesLatestDeadline() {
        val first = requireNotNull(BackupCooldown.deadline(BackupCooldown.encode(60, 1_000, 10_000, 3)))
        assertEquals(60_000, BackupCooldown.remainingMillis(first, 1_000_000, 1_000, 4))
        val rebased = requireNotNull(BackupCooldown.deadline(BackupCooldown.rebaseAfterReboot(first, 1_000_000, 1_000, 4)))
        assertEquals(60_000, BackupCooldown.remainingMillis(rebased, 1_000_000, 1_000, 4))

        val original = BackupCooldown.encode(60, 1_000, 10_000, 4)
        val unchanged = requireNotNull(BackupCooldown.deadline(BackupCooldown.extend(original, 20, 31_000, 40_000, 4)))
        assertEquals(30_000, BackupCooldown.remainingMillis(unchanged, 31_000, 40_000, 4))
        val extended = requireNotNull(BackupCooldown.deadline(BackupCooldown.extend(original, 120, 31_000, 40_000, 4)))
        assertEquals(120_000, BackupCooldown.remainingMillis(extended, 31_000, 40_000, 4))
    }

    @Test fun noCooldownAndUnknownWaitDoNotInventCountdowns() {
        assertNull(BackupCooldown.deadline(null))
        assertNull(BackupCooldown.deadline("unknown"))
        assertNull(BackupCooldown.cardStatus(null, null, manuallyPaused = false, operation = null))
        assertEquals("Waiting for Telegram", BackupCooldown.cardStatus("unknown", null, false, null))
    }

    @Test fun manualPauseTakesPrecedenceAndExpiredCooldownCreatesNoNewDelayedWork() {
        assertEquals("Backup is manually paused", BackupCooldown.cardStatus("v2|100|100|1|100", 30_000, true, null))
        assertEquals("Automatic resume is off while backup is manually paused.",
            BackupCooldown.automaticResumeText("v2|100|100|1|100", 30_000, backupEnabled = true, manuallyPaused = true))
        assertEquals("The scheduler is checking eligible work. Android may defer uploads.",
            BackupCooldown.automaticResumeText("v2|100|100|1|100", 0, backupEnabled = true, manuallyPaused = false))
        assertNull(BackupCooldown.resumeDelayMillis(0))
        assertEquals(1_000L, BackupCooldown.resumeDelayMillis(1_000))
    }
}
