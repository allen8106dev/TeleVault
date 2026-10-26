package com.allen.televault.domain.model

import java.util.UUID

/** Metadata identity avoids rehashing unchanged discoveries; SHA-256 remains the final identity. */
object BackupPolicy {
    fun identity(account: Long, chat: Long, photo: DevicePhoto): String = UUID.nameUUIDFromBytes(
        "$account|$chat|${photo.uri}|${photo.size}|${photo.modifiedAt}|${photo.createdAt}|${photo.name}".toByteArray(Charsets.UTF_8)
    ).toString()

    fun eligible(photo: DevicePhoto, videos: Boolean, albums: Set<String>): Boolean =
        photo.size in 1..FileMetadata.MAX_FILE_SIZE &&
            (photo.mimeType.startsWith("image/") || videos && photo.mimeType.startsWith("video/")) &&
            (albums.isEmpty() || photo.album in albums)

    fun canSafelyRequeue(state: String, pendingMessageId: Long?): Boolean =
        state !in setOf("COMPLETED", "CANCELLED") && pendingMessageId == null
}
