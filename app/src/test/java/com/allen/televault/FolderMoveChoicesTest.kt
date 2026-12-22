package com.allen.televault

import com.allen.televault.data.local.ManagedFolderEntity
import com.allen.televault.feature.files.folderMoveChoices
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderMoveChoicesTest {
    private fun folder(id: String, name: String, parent: String? = null) =
        ManagedFolderEntity(id, 7, -100, parent, name, name.lowercase(), 0, 0)

    @Test fun destinationsKeepTheirFullPathsAndSortedOrder() {
        val folders = listOf(
            folder("d", "Documents"), folder("photo", "Photos"),
            folder("holiday", "Holiday", "photo"), folder("archive", "Archive", "d"),
        )
        assertEquals(listOf("d" to "Documents", "archive" to "Documents/Archive",
            "photo" to "Photos", "holiday" to "Photos/Holiday"),
            folderMoveChoices(folders).map { it.id to it.path })
    }

    @Test fun missingParentsAndCyclesRetainTheExistingBoundedPathBehavior() {
        val folders = listOf(folder("orphan", "Orphan", "missing"), folder("a", "A", "b"), folder("b", "B", "a"))
        val choices = folderMoveChoices(folders).associate { it.id to it.path }
        assertEquals("Orphan", choices.getValue("orphan"))
        assertEquals(32, choices.getValue("a").split('/').size)
        assertEquals(32, choices.getValue("b").split('/').size)
        assertEquals("A", choices.getValue("a").substringAfterLast('/'))
        assertEquals("B", choices.getValue("b").substringAfterLast('/'))
    }
}
