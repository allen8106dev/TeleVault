package com.allen.televault

import com.allen.televault.data.repository.TransferProgressThrottle
import org.junit.Assert.*
import org.junit.Test

class TransferProgressThrottleTest {
    @Test fun fastTransfersCannotBypassThePersistenceIntervalWithLargeByteDeltas() {
        val throttle = TransferProgressThrottle()
        val writes = (0L..2_000L).count { ms -> throttle.shouldPersist(ms * 1024 * 1024, Long.MAX_VALUE, ms) }
        assertEquals(3, writes) // initial, 750 ms, 1500 ms, even at 1 GiB/s.
    }

    @Test fun initialAndCompletedBytesPersistImmediatelyButDuplicateCompletionDoesNot() {
        val throttle = TransferProgressThrottle()
        assertTrue(throttle.shouldPersist(0, 100, 0))
        assertFalse(throttle.shouldPersist(90, 100, 5))
        assertTrue(throttle.shouldPersist(100, 100, 10))
        assertFalse(throttle.shouldPersist(100, 100, 11))
        assertFalse(throttle.shouldPersist(100, 100, 2_000))
    }

    @Test fun intervalBoundaryAndCorrectedTotalsAreRecorded() {
        val throttle = TransferProgressThrottle()
        assertTrue(throttle.shouldPersist(1, 100, 50))
        assertFalse(throttle.shouldPersist(50, 100, 799))
        assertTrue(throttle.shouldPersist(50, 100, 800))
        assertTrue(throttle.shouldPersist(90, 90, 801))
        assertTrue(throttle.shouldPersist(100, 100, 802))
    }

    @Test fun emptyOrUnknownTotalsDoNotTurnEveryCallbackIntoCompletion() {
        val throttle = TransferProgressThrottle()
        assertTrue(throttle.shouldPersist(0, 0, 1))
        assertFalse(throttle.shouldPersist(1, 0, 2))
        assertTrue(throttle.shouldPersist(2, 0, 751))
        assertTrue(throttle.shouldPersist(2, 2, 752))
    }

    @Test fun transferInstancesHaveIndependentBudgets() {
        val upload = TransferProgressThrottle()
        val download = TransferProgressThrottle()
        assertTrue(upload.shouldPersist(4, 10, 100))
        assertTrue(download.shouldPersist(4, 10, 101))
        assertFalse(upload.shouldPersist(5, 10, 102))
        assertTrue(download.shouldPersist(10, 10, 102))
    }
}
