package com.allen.televault

import android.content.Intent
import android.net.Uri
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.files.documentViewIntent
import org.junit.Assert.*
import org.junit.Test

class DocumentOpenerTest {
    @Test fun externalOpeningGrantsOnlyReadAccessToTheVerifiedContentUri() {
        val uri = Uri.parse("content://com.allen.televault.fileprovider/shared_files/test.pdf")
        val file = CloudFileEntity("7:-100:1", "1", 7, -100, 1, 4, "report.pdf", "application/pdf", 42, 1, 2, "ab".repeat(32))
        val intent = documentViewIntent(file, uri)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/pdf", intent.type)
        assertEquals(uri, intent.data)
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val chooser = Intent.createChooser(intent, "Open document")
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
    }
}
