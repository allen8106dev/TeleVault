package com.allen.televault

import com.allen.televault.data.documents.PickerDocumentId
import org.junit.Assert.*
import org.junit.Test

class PickerDocumentIdTest {
    @Test fun durableReferencesRoundTripWithoutPathsOrTransientFileIds() {
        for (kind in listOf("root", "photos", "files", "file")) {
            val id = PickerDocumentId(7, -100, kind, if (kind == "file") 123 else 0)
            assertEquals(id, PickerDocumentId.parse(id.encode()))
        }
        assertNotEquals(PickerDocumentId(7, -100, "file", 123).encode(), PickerDocumentId(8, -100, "file", 123).encode())
        assertNotEquals(PickerDocumentId(7, -100, "file", 123).encode(), PickerDocumentId(7, -200, "file", 123).encode())
    }

    @Test fun malformedAndNonCanonicalReferencesAreRejected() {
        for (id in listOf("", "../private/session", "content://private", "tv1:0:-100:root:0", "tv1:7:0:root:0",
            "tv1:07:-100:root:0", "tv1:7:-100:root:1", "tv1:7:-100:file:0", "tv1:7:-100:file:-1",
            "tv1:7:-100:unknown:0", "tv1:7:-100:file:123:extra", "tv1:9223372036854775808:-100:file:1")) {
            assertNull(id, PickerDocumentId.parse(id))
        }
    }
}
