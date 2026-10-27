package com.allen.televault.core.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class NonNullStringStateSaverTest {
    @Test fun nullOrUnexpectedRestoredValueBecomesEmptyText() {
        assertEquals("", restoredNonNullText(null))
        assertEquals("", restoredNonNullText(42))
    }

    @Test fun validRestoredTextIsPreserved() {
        assertEquals("-1001234567890", restoredNonNullText("-1001234567890"))
        assertEquals("", restoredNonNullText(""))
    }

    @Test fun saveableStateRestoresOnlyNonNullTextAndPreservesValidInput() {
        assertEquals("", NonNullStringStateSaver.restore(42))
        assertEquals("-1001234567890", NonNullStringStateSaver.restore("-1001234567890"))
    }
}
