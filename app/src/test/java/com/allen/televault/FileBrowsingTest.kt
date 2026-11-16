package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.files.FileBrowsing
import com.allen.televault.feature.files.FileKind
import org.junit.Assert.*
import org.junit.Test

class FileBrowsingTest {
    private fun file(id: String, name: String, mime: String = "application/pdf", folder: String = "", folderId: String? = null, size: Long = 10) =
        CloudFileEntity(id, id, 7, -100, 1, 1, name, mime, size, 1, 1, null, folder = folder, folderId = folderId)

    @Test fun searchFindsFilesAcrossManagedAndLegacyFolders() {
        val root = file("a", "Root.pdf")
        val nested = file("b", "Holiday.pdf", folder = "Trips/India", folderId = "india")
        val legacy = file("c", "Holiday.jpg", "image/jpeg", "Trips")
        val files = listOf(root, nested, legacy)
        assertEquals(listOf(root), FileBrowsing.visible(files, "", FileKind.ALL, null, "", "Name"))
        assertEquals(setOf(nested, legacy), FileBrowsing.visible(files, "HOLIDAY", FileKind.ALL, null, "", "Name").toSet())
        assertEquals(listOf(nested), FileBrowsing.visible(files, "India holiday", FileKind.DOCUMENTS, null, "", "Name"))
        assertEquals(listOf(legacy), FileBrowsing.visible(files, "Holiday", FileKind.IMAGES, "india", "Trips/India", "Name"))
    }

    @Test fun browsingDoesNotMixSiblingFoldersOrRootWithLegacyPaths() {
        val managed = file("a", "Report.pdf", folder = "Trips", folderId = "trips")
        val legacy = file("b", "Old.pdf", folder = "Trips")
        val sibling = file("c", "Other.pdf", folder = "Other", folderId = "other")
        assertEquals(setOf(managed, legacy), FileBrowsing.visible(listOf(managed, legacy, sibling), "  ", FileKind.ALL, "trips", "Trips", "Newest").toSet())
    }

    @Test fun sortingHasStableTiesAndLargestFirst() {
        val a = file("a", "same.pdf", size = 4)
        val b = file("b", "same.pdf", size = 100)
        assertEquals(listOf(a, b), FileBrowsing.visible(listOf(b, a), "", FileKind.ALL, null, "", "Name"))
        assertEquals(listOf(b, a), FileBrowsing.visible(listOf(a, b), "", FileKind.ALL, null, "", "Size"))
    }

    @Test fun genericMimeMediaUsesTheSameExtensionFallbackAsTheViewer() {
        val photo = file("p", "holiday.JPG", "application/octet-stream")
        val video = file("v", "clip.mp4", "")
        assertEquals(listOf(photo), FileBrowsing.visible(listOf(photo, video), "", FileKind.IMAGES, null, "", "Name"))
        assertEquals(listOf(video), FileBrowsing.visible(listOf(photo, video), "", FileKind.VIDEOS, null, "", "Name"))
        assertTrue(FileBrowsing.visible(listOf(photo, video), "", FileKind.DOCUMENTS, null, "", "Name").isEmpty())
    }

    @Test fun audioFilterIncludesGenericMimeVoiceNotesAndExcludesDocuments() {
        val voice = file("a", "PTT.opus", "application/octet-stream")
        val music = file("b", "song.mp3", "audio/mpeg")
        val document = file("c", "transcript.txt")
        assertEquals(setOf(voice, music), FileBrowsing.visible(listOf(voice, music, document), "",
            FileKind.AUDIO, null, "", "Name").toSet())
        assertEquals(listOf(document), FileBrowsing.visible(listOf(voice, music, document), "",
            FileKind.DOCUMENTS, null, "", "Name"))
    }
}
