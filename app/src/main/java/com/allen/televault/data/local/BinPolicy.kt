package com.allen.televault.data.local

/** Pure Bin semantics: logical removal is not local deletion, cloud deletion, or album membership removal. */
data class AlbumMembershipResult(val added: Int, val duplicates: Int)
data class BinMoveResult(val moved: Int, val duplicates: Int)
data class BinRestoreResult(val restored: Int, val missingLocal: Int, val missingCloud: Int)

data class PermanentDeleteResult(
    val localUris: List<String>,
    val cloudFiles: List<CloudFileEntity>,
    val preservedCloud: Int,
    val mediaKeys: List<String>,
)

object BinPolicy {

    data class PermanentDeletePlan(
        val deleteLocalUris: List<String>,
        val deleteCloudKeys: List<String>,
        val preserveCloudKeys: List<String>,
        val mediaKeys: List<String>,
    )

    fun libraryVisible(
        mediaKey: String,
        deviceUri: String?,
        cloudKey: String?,
        binnedKeys: Set<String>,
        binnedDeviceUris: Set<String>,
        binnedCloudKeys: Set<String>,
    ): Boolean {
        if (mediaKey in binnedKeys) return false
        if (deviceUri != null && deviceUri in binnedDeviceUris) return false
        if (cloudKey != null && cloudKey in binnedCloudKeys) return false
        return true
    }

    fun canDeleteCloud(
        cloudKey: String?,
        otherLiveAlbumCloudRefs: Int,
        otherBinnedCloudRefs: Int,
    ): Boolean =
        !cloudKey.isNullOrBlank() &&
            otherLiveAlbumCloudRefs <= 0 &&
            otherBinnedCloudRefs <= 0

    /**
     * Creates a deletion plan using reference counts calculated by the repository.
     * This function performs no database, filesystem, or Telegram operations.
     */
    fun planPermanentDelete(
        items: List<BinnedMediaEntity>,
        albumCloudRefCounts: Map<String, Int>,
        binnedCloudRefCounts: Map<Pair<String, String>, Int>,
    ): PermanentDeletePlan {
        val local = linkedSetOf<String>()
        val deleteCloud = linkedSetOf<String>()
        val preserveCloud = linkedSetOf<String>()

        items.forEach { item ->
            item.deviceUri?.let(local::add)

            val cloudKey = item.cloudKey
            if (cloudKey.isNullOrBlank()) return@forEach

            val albumRefs = albumCloudRefCounts[cloudKey] ?: 0
            val binnedRefs =
                binnedCloudRefCounts[cloudKey to item.mediaKey] ?: 0

            if (canDeleteCloud(cloudKey, albumRefs, binnedRefs)) {
                deleteCloud.add(cloudKey)
            } else {
                preserveCloud.add(cloudKey)
            }
        }

        return PermanentDeletePlan(
            deleteLocalUris = local.toList(),
            deleteCloudKeys = deleteCloud.toList(),
            preserveCloudKeys = preserveCloud.toList(),
            mediaKeys = items.map { it.mediaKey },
        )
    }

    fun restoreDoesNotUpload(): Boolean = true

    fun expiresAutomatically(): Boolean = false
}

