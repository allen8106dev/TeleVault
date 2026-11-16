package com.allen.televault

import com.allen.televault.data.preferences.BackupPreferences
import com.allen.televault.data.repository.BackupAlbumSelection
import org.junit.Assert.*
import org.junit.Test

class BackupAlbumSelectionTest {
    @Test fun turningOffOneFolderFromAllDoesNotKeepBackingUpThatFolder() {
        val all = BackupPreferences(enabled = true, account = 7, chat = -100)
        val next = BackupAlbumSelection.change(all, 7, -100, setOf("Camera", "WhatsApp"), "WhatsApp", false)
        assertTrue(next.enabled)
        assertEquals(setOf("Camera"), next.albums)
    }
    @Test fun turningOffTheLastFolderDisablesBackupInsteadOfSelectingAll() {
        val only = BackupPreferences(enabled = true, albums = setOf("Camera"), account = 7, chat = -100)
        assertFalse(BackupAlbumSelection.change(only, 7, -100, setOf("Camera"), "Camera", false).enabled)
    }
    @Test fun switchingFoldersPreservesPauseAndVideosAndDoesNotCrossDestinations() {
        val old = BackupPreferences(true, true, true, setOf("Camera"), 7, -100)
        val same = BackupAlbumSelection.change(old, 7, -100, setOf("Camera", "WhatsApp"), "WhatsApp", true)
        assertTrue(same.paused)
        assertTrue(same.videos)
        assertEquals(setOf("Camera", "WhatsApp"), same.albums)
        for (scope in listOf(8L to -100L, 7L to -200L)) {
            val changed = BackupAlbumSelection.change(old, scope.first, scope.second, setOf("Camera"), "WhatsApp", true)
            assertEquals(setOf("WhatsApp"), changed.albums)
            assertFalse(changed.paused)
            assertFalse(changed.videos)
            assertEquals(scope.first, changed.account)
            assertEquals(scope.second, changed.chat)
        }
    }
    @Test fun enablingOneFolderAfterDisablingBackupDoesNotSilentlyEnableOldFolders() {
        val old = BackupPreferences(false, true, true, setOf("Camera", "Downloads"), 7, -100)
        val next = BackupAlbumSelection.change(old, 7, -100, setOf("Camera", "Downloads"), "WhatsApp", true)
        assertEquals(setOf("WhatsApp"), next.albums)
        assertTrue(next.enabled)
        assertTrue(next.videos)
        assertTrue(next.paused)
    }
}
