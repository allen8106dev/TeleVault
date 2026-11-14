package com.allen.televault

import com.allen.televault.feature.home.VaultViewModel
import org.junit.Assert.*
import org.junit.Test

class GalleryFileSnapshotTest {
    @Test fun oldAccountOrDestinationCannotSatisfyGalleryLoadingGate() {
        val snapshot = VaultViewModel.FilesSnapshot(loaded = true, accountId = 7, chatId = -100)
        assertTrue(snapshot.loadedFor(7, -100)) // A genuinely empty, loaded vault is ready too.
        assertFalse(snapshot.loadedFor(8, -100))
        assertFalse(snapshot.loadedFor(7, -200))
        assertFalse(snapshot.copy(loaded = false).loadedFor(7, -100))
    }
}
