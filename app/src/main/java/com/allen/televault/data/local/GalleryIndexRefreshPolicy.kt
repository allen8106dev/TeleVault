package com.allen.televault.data.local

/** Determines whether a completed in-memory MediaStore index is still valid for this permission scope. */
object GalleryIndexRefreshPolicy {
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
