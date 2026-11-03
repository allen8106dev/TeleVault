package com.allen.televault.data.local

/** Determines whether a completed in-memory MediaStore index is still valid for this permission scope. */
object GalleryIndexRefreshPolicy {
    fun canStartFreeUpWorkflow(snapshotReady: Boolean, refreshing: Boolean, lastRefreshFailed: Boolean): Boolean =
        snapshotReady && !refreshing && !lastRefreshFailed

    fun shouldRefresh(
        hasSnapshot: Boolean,
        dirty: Boolean,
        cachedAccess: MediaAccess?,
        currentAccess: MediaAccess,
        cachedCheckpoint: MediaGenerationCheckpoint?,
        currentCheckpoint: MediaGenerationCheckpoint?,
    ): Boolean = !hasSnapshot || dirty || cachedAccess != currentAccess ||
        (cachedCheckpoint != null && currentCheckpoint != null && cachedCheckpoint != currentCheckpoint) ||
        (cachedCheckpoint != null) != (currentCheckpoint != null)
}
