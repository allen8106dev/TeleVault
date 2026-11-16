package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.MediaViewPhase
import com.allen.televault.feature.home.MediaViewState
import com.allen.televault.feature.home.forViewer
import com.allen.televault.feature.home.readyPathFor
import com.allen.televault.feature.home.supportsInAppMediaViewer
import com.allen.televault.feature.home.isAudio
import com.allen.televault.feature.files.onDriveFileSelected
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

    @Test fun documentsRequestAnExternalOpenerInsteadOfTheMediaViewer() {
        for (document in listOf(file("application/pdf"), file("application/octet-stream"))) {
            var openedInViewer = false
            var openedAsDocument = false
            onDriveFileSelected(document, { openedInViewer = true }, { openedAsDocument = it == document })
            assertFalse(document.supportsInAppMediaViewer())
            assertFalse(openedInViewer)
            assertTrue(openedAsDocument)
        }
    }

    @Test fun audioAndVoiceNotesUseThePlayerIncludingGenericMimeExtensions() {
        val audio = listOf(file("audio/mpeg"), file("audio/ogg"), file("audio/mp4")) +
            listOf("MP3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "amr").map {
                file("application/octet-stream").copy(name = "voice.$it")
            }
        for (item in audio) {
            var opened: CloudFileEntity? = null
            onDriveFileSelected(item, { opened = it }, { fail("Audio must open in the player") })
            assertTrue(item.isAudio())
            assertEquals(item, opened)
        }
        assertFalse(file("application/pdf").copy(name = "voice.mp3").isAudio())
        assertFalse(file("application/octet-stream").copy(name = "voice.mp3.txt").isAudio())
    }

    @Test fun filesWithGenericOctetStreamMimeTypeResolveByExtension() {
        val imageByExt = file("application/octet-stream").copy(name = "vacation.jpg")
        val videoByExt = file("application/octet-stream").copy(name = "recording.mp4")
        val docByExt = file("application/octet-stream").copy(name = "notes.txt")

        assertTrue("vacation.jpg with octet-stream must support in-app viewer", imageByExt.supportsInAppMediaViewer())
        assertTrue("recording.mp4 with octet-stream must support in-app viewer", videoByExt.supportsInAppMediaViewer())
        assertFalse("notes.txt must not support in-app media viewer", docByExt.supportsInAppMediaViewer())

        var openedMedia = false
        var openedDoc = false
        onDriveFileSelected(videoByExt, { openedMedia = true }, { openedDoc = true })
        assertTrue("recording.mp4 should route to media viewer", openedMedia)
        assertFalse("recording.mp4 should not route to document details", openedDoc)
    }

    @Test fun byteTicksDoNotChangeViewerRenderingButVerificationAndErrorsDo() {
        val state = MediaViewState(key = "item", bytes = 512, total = 1024, phase = MediaViewPhase.DOWNLOADING)
        assertEquals(state.forViewer(), state.copy(bytes = 900).forViewer())
        assertEquals(0L, state.forViewer().bytes)
        assertEquals(0L, state.forViewer().total)
        assertNotEquals(state.forViewer(), state.copy(phase = MediaViewPhase.VERIFYING).forViewer())
        assertEquals("retry", state.copy(error = "retry").forViewer().error)
    }

    @Test fun originalsAreUsableOnlyAfterVerificationForTheExactCurrentItem() {
        val state = MediaViewState(key = "item", path = "/verified/media", phase = MediaViewPhase.VERIFYING)
        assertNull(state.readyPathFor("item"))
        assertNull(state.copy(phase = MediaViewPhase.READY).readyPathFor("other"))
        assertNull(state.copy(phase = MediaViewPhase.READY).readyPathFor(null))
        assertNull(state.copy(path = " ", phase = MediaViewPhase.READY).readyPathFor("item"))
        assertNull(state.copy(error = "failed", phase = MediaViewPhase.READY).readyPathFor("item"))
        assertEquals("/verified/media", state.copy(phase = MediaViewPhase.READY).readyPathFor("item"))
    }
}
