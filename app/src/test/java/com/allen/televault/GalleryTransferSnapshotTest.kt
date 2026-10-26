package com.allen.televault

import com.allen.televault.data.local.TransferEntity
import com.allen.televault.domain.usecase.GalleryTransferSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryTransferSnapshotTest {
    @Test fun uploadProgressDoesNotChangeGalleryBadgeSnapshot() {
        val queued = TransferEntity("t1", 1, -100, "UPLOAD", state = "UPLOADING", name = "large-video.mp4", totalBytes = 1_000_000)
        val afterProgress = queued.copy(transferredBytes = 512_000)

        assertEquals(GalleryTransferSnapshot.forBadges(listOf(queued)), GalleryTransferSnapshot.forBadges(listOf(afterProgress)))
    }

    @Test fun badgeSnapshotStillChangesWhenTransferStateChanges() {
        val queued = TransferEntity("t1", 1, -100, "UPLOAD", state = "QUEUED", name = "photo.jpg")
        val failed = queued.copy(state = "FAILED", error = "Network unavailable")

        assertEquals("QUEUED", GalleryTransferSnapshot.forBadges(listOf(queued)).single().state)
        assertEquals("FAILED", GalleryTransferSnapshot.forBadges(listOf(failed)).single().state)
    }
}
