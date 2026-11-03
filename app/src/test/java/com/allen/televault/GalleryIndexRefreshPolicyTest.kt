package com.allen.televault

import com.allen.televault.data.local.GalleryIndexRefreshPolicy
import com.allen.televault.data.local.MediaAccess
import com.allen.televault.data.local.MediaGenerationCheckpoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryIndexRefreshPolicyTest {
    private val access = MediaAccess(images = true, videos = true, selected = false)
    private val checkpoint = MediaGenerationCheckpoint("version", 100)

    @Test fun unchangedCompleteIndexIsReused() {
        assertFalse(GalleryIndexRefreshPolicy.shouldRefresh(true, false, access, access, checkpoint, checkpoint))
    }

    @Test fun missingSnapshotDirtyIndexChangedCheckpointOrPermissionScopeRefreshes() {
        assertTrue(GalleryIndexRefreshPolicy.shouldRefresh(false, false, access, access, checkpoint, checkpoint))
        assertTrue(GalleryIndexRefreshPolicy.shouldRefresh(true, true, access, access, checkpoint, checkpoint))
        assertTrue(GalleryIndexRefreshPolicy.shouldRefresh(true, false, access, access, checkpoint, checkpoint.copy(generation = 101)))
        assertTrue(GalleryIndexRefreshPolicy.shouldRefresh(true, false, access, access.copy(videos = false), checkpoint, checkpoint))
        assertTrue(GalleryIndexRefreshPolicy.shouldRefresh(true, false, access, access, null, checkpoint))
    }

    @Test fun unsupportedGenerationCheckpointUsesChangeObserverAndPermissionScope() {
        assertFalse(GalleryIndexRefreshPolicy.shouldRefresh(true, false, access, access, null, null))
        assertTrue(GalleryIndexRefreshPolicy.shouldRefresh(true, true, access, access, null, null))
    }

    @Test fun freeUpWorkflowWaitsForRefreshAndRejectsFailedOrUnavailableSnapshots() {
        assertFalse(GalleryIndexRefreshPolicy.canStartFreeUpWorkflow(snapshotReady = true, refreshing = true, lastRefreshFailed = false))
        assertFalse(GalleryIndexRefreshPolicy.canStartFreeUpWorkflow(snapshotReady = true, refreshing = false, lastRefreshFailed = true))
        assertFalse(GalleryIndexRefreshPolicy.canStartFreeUpWorkflow(snapshotReady = false, refreshing = false, lastRefreshFailed = false))
        assertTrue(GalleryIndexRefreshPolicy.canStartFreeUpWorkflow(snapshotReady = true, refreshing = false, lastRefreshFailed = false))
    }
}
