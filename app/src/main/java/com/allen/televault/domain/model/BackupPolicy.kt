package com.allen.televault.domain.model

import java.util.UUID

/** Metadata identity avoids rehashing unchanged discoveries; SHA-256 remains the final identity. */
object BackupPolicy {
    fun identity(account: Long, chat: Long, photo: DevicePhoto): String {
        // Preserve identities created before generation tracking on API 26–29 and during upgrade.
        val generation = if (photo.generationModified > 0) "|${photo.generationModified}" else ""
        return UUID.nameUUIDFromBytes(
            "$account|$chat|${photo.uri}|${photo.size}|${photo.modifiedAt}$generation|${photo.createdAt}|${photo.name}".toByteArray(Charsets.UTF_8)
        ).toString()
    }

    fun eligible(photo: DevicePhoto, videos: Boolean, albums: Set<String>): Boolean =
        photo.size in 1..FileMetadata.MAX_FILE_SIZE &&
            (photo.mimeType.startsWith("image/") || videos && photo.mimeType.startsWith("video/")) &&
            (albums.isEmpty() || photo.album in albums)

    fun canSafelyRequeue(state: String, pendingMessageId: Long?): Boolean =
        state !in setOf("COMPLETED", "CANCELLED") && pendingMessageId == null
}
