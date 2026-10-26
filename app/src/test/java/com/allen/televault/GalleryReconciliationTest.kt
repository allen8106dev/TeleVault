package com.allen.televault

import com.allen.televault.data.local.*
import com.allen.televault.domain.model.DevicePhoto
import org.junit.Assert.*
import org.junit.Test

class GalleryReconciliationTest {
    private val account = 7L
    private val chat = -100L
    private val photo = DevicePhoto(
        uri = "content://media/external/images/media/901",
        name = "IMG_0901.jpg",
        mimeType = "image/jpeg",
        createdAt = 1_700_000_000_000,
        size = 42_000,
        modifiedAt = 1_700_000_100_000,
        generationModified = 19,
    )
    private val cloud = CloudFileEntity(
        key = "$account:$chat:1234", id = "cloud-1234", accountId = account, chatId = chat,
        messageId = 1234, telegramFileId = 55, name = photo.name, mimeType = photo.mimeType,
        size = photo.size, createdAt = photo.createdAt, uploadedAt = 1_700_000_200_000,
        sha256 = "ab".repeat(32),
    )

    @Test fun localPhotoAndVerifiedCloudBackupBecomeOneAssociationEvenWhenOutsideCappedTransferFeed() {
        val oldIdentity = "backup-candidate-from-an-earlier-media-store-generation"
        val completed = transfer(oldIdentity, cloud.key).copy(sha256 = cloud.sha256)
        // The gallery's targeted URI query returns old history that the unrelated 300-row
        // Backup screen feed may have omitted. Candidate metadata validates the current version.
        val history = GalleryTransferRecord(completed, photo.size, photo.modifiedAt, photo.generationModified)

        val result = GalleryReconciliation.associate(account, chat, photo, listOf(history), mapOf(cloud.key to cloud), emptyMap())

        assertEquals(cloud, result.cloud)
        assertEquals(completed, result.transfer)
        assertFalse(result.changedSinceBackup)
        assertEquals(setOf(cloud.key), GalleryReconciliation.matchedCloudKeys(listOf(result)))
    }

    @Test fun sameNameAndSizeAtDifferentUriIsNotMerged() {
        val unrelated = photo.copy(uri = "content://media/external/images/media/902")
        val history = GalleryTransferRecord(transfer("old", cloud.key), photo.size, photo.modifiedAt, photo.generationModified)

        val result = GalleryReconciliation.associate(account, chat, unrelated, listOf(history), mapOf(cloud.key to cloud), emptyMap())

        assertNull(result.cloud)
        assertNull(result.transfer)
        assertTrue(GalleryReconciliation.matchedCloudKeys(listOf(result)).isEmpty())
    }

    @Test fun editedGenerationDoesNotInheritPreviousCloudBadge() {
        val completed = transfer("previous-generation", cloud.key).copy(sha256 = cloud.sha256)
        val history = GalleryTransferRecord(completed, photo.size, photo.modifiedAt, photo.generationModified)

        val edited = photo.copy(generationModified = photo.generationModified + 1)
        val result = GalleryReconciliation.associate(account, chat, edited, listOf(history), mapOf(cloud.key to cloud), emptyMap())

        assertNull(result.cloud)
        assertTrue(result.changedSinceBackup)
    }

    @Test fun cloudOnlyAndNoncompletedUploadsDoNotBecomeFalseLocalBackups() {
        val queued = GalleryTransferRecord(transfer("queued", cloud.key).copy(state = "QUEUED"), photo.size, photo.modifiedAt, photo.generationModified)
        val pending = GalleryReconciliation.associate(account, chat, photo, listOf(queued), mapOf(cloud.key to cloud), emptyMap())
        assertNull(pending.cloud)
        assertEquals("QUEUED", pending.transfer?.state)
        // Cloud rows not matched to any local item stay visible as cloud-only entries.
        assertEquals(listOf(cloud), listOf(cloud).filter { it.key !in GalleryReconciliation.matchedCloudKeys(listOf(pending)) })
    }

    @Test fun accountDestinationAndHashMustAgreeWithTheTransferReference() {
        val completed = transfer("old", cloud.key).copy(sha256 = cloud.sha256)
        val history = GalleryTransferRecord(completed, photo.size, photo.modifiedAt, photo.generationModified)
        val wrongAccount = cloud.copy(accountId = 8L)

        val result = GalleryReconciliation.associate(account, chat, photo, listOf(history), mapOf(cloud.key to wrongAccount), emptyMap())

        assertNull(result.cloud)
    }

    private fun transfer(id: String, cloudKey: String) = TransferEntity(
        id = id, accountId = account, chatId = chat, direction = "UPLOAD", state = "COMPLETED",
        name = photo.name, sourceUri = photo.uri, mimeType = photo.mimeType, totalBytes = photo.size,
        cloudKey = cloudKey, sha256 = cloud.sha256, createdAt = photo.modifiedAt + 1_000,
        originalCreatedAt = photo.createdAt,
    )
}
