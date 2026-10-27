package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.MediaViewPhase
import com.allen.televault.feature.home.MediaViewState
import com.allen.televault.feature.home.mediaViewProgressText
import com.allen.televault.feature.home.supportsInAppMediaViewer
import com.allen.televault.core.navigation.onDriveFileSelected
import org.junit.Assert.*
import org.junit.Test

class CloudMediaViewerRoutingTest {
    private fun file(mime: String) = CloudFileEntity(
        key = "7:-100:1", id = "file-1", accountId = 7, chatId = -100, messageId = 1,
        telegramFileId = 4, name = "item", mimeType = mime, size = 42,
        createdAt = 1, uploadedAt = 2, sha256 = "ab".repeat(32),
    )

    @Test fun imageAndVideoUseTheInAppViewer() {
        for (media in listOf(file("image/jpeg"), file("video/mp4"))) {
            var openedInViewer = false
            var openedAsDocument = false
            onDriveFileSelected(media, { openedInViewer = it == media }, { openedAsDocument = true })
            assertTrue(media.supportsInAppMediaViewer())
            assertTrue(openedInViewer)
            assertFalse(openedAsDocument)
        }
    }

    @Test fun documentsKeepTheExistingDownloadAndOpenDetailsFlow() {
        for (document in listOf(file("application/pdf"), file("application/octet-stream"))) {
            var openedInViewer = false
            var openedAsDocument = false
            onDriveFileSelected(document, { openedInViewer = true }, { openedAsDocument = it == document })
            assertFalse(document.supportsInAppMediaViewer())
            assertFalse(openedInViewer)
            assertTrue(openedAsDocument)
        }
    }

    @Test fun viewerExplainsPreparationDownloadAndIntegrityVerification() {
        assertEquals("Preparing video for local playback...",
            mediaViewProgressText(true, MediaViewState(phase = MediaViewPhase.PREPARING)))
        assertTrue(mediaViewProgressText(true, MediaViewState(bytes = 512, total = 1024,
            phase = MediaViewPhase.DOWNLOADING)).contains("Downloading video"))
        assertTrue(mediaViewProgressText(false, MediaViewState(phase = MediaViewPhase.VERIFYING)).contains("SHA-256"))
    }
}
