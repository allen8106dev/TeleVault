package com.allen.televault

import com.allen.televault.feature.home.VaultViewModel.FreeSpaceState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeUpScanResultTest {
    @Test fun firstRequestDoesNotConsumeTheInitialEmptyState() {
        assertFalse(FreeSpaceState().finishedScan(1))
        assertFalse(FreeSpaceState(scanId = 1, scanning = true).finishedScan(1))
        assertTrue(FreeSpaceState(scanId = 1, result = "Analysis complete.").finishedScan(1))
    }

    @Test fun secondRequestCannotConsumeThePreviousCompletedScan() {
        val previous = FreeSpaceState(scanId = 1, result = "Analysis complete.")
        assertFalse(previous.finishedScan(2))
        assertFalse(previous.finishedScan(null))
        assertTrue(previous.copy(scanId = 2).finishedScan(2))
    }

    @Test fun cancellationAndFailureAreTerminalOnlyForTheirOwnRequest() {
        val cancelled = FreeSpaceState(scanId = 3, result = "Scan cancelled.")
        assertTrue(cancelled.finishedScan(3))
        assertFalse(cancelled.finishedScan(4))
        assertFalse(cancelled.copy(result = null).finishedScan(3))
    }
}
