package com.allen.televault.data.repository

import com.allen.televault.data.preferences.BackupPreferences

/** Expands the legacy empty/all selection before removing one explicitly chosen folder. */
internal object BackupAlbumSelection {
    fun change(previous: BackupPreferences, account: Long, chat: Long, available: Set<String>, album: String, enabled: Boolean): BackupPreferences {
        val sameScope = previous.account == account && previous.chat == chat
        val selected = if (!sameScope || !previous.enabled) emptySet() else previous.albums.ifEmpty { available }
        val next = if (enabled) selected + album else selected - album
        return BackupPreferences(next.isNotEmpty(), sameScope && previous.paused, sameScope && previous.videos, next, account, chat)
    }
}
