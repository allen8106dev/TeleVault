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

    @Test fun indexedUploadHistoryPreservesScopedAssociationWithoutRepeatedFullListFiltering() {
        val matching = GalleryTransferRecord(transfer("matching", cloud.key).copy(sha256 = cloud.sha256), photo.size, photo.modifiedAt, photo.generationModified)
        val otherUri = GalleryTransferRecord(transfer("other-uri", cloud.key).copy(sourceUri = "content://media/other"), photo.size, photo.modifiedAt, photo.generationModified)
        val otherAccount = GalleryTransferRecord(transfer("other-account", cloud.key).copy(accountId = account + 1), photo.size, photo.modifiedAt, photo.generationModified)
        val index = GalleryReconciliation.indexUploads(account, chat, listOf(matching, otherUri, otherAccount))

        assertEquals(listOf(matching), index[photo.uri])
        assertEquals(listOf(otherUri), index["content://media/other"])
        assertFalse(index.values.flatten().contains(otherAccount))
        assertEquals(GalleryReconciliation.associate(account, chat, photo, listOf(matching), mapOf(cloud.key to cloud), emptyMap()),
            GalleryReconciliation.associateIndexed(account, chat, photo, index, mapOf(cloud.key to cloud), emptyMap()))
    }

    @Test fun sameNameAndSizeAtDifferentUriIsNotMerged() {
        val unrelated = photo.copy(uri = "content://media/external/images/media/902")
        val history = GalleryTransferRecord(transfer("old", cloud.key), photo.size, photo.modifiedAt, photo.generationModified)

        val result = GalleryReconciliation.associate(account, chat, unrelated, listOf(history), mapOf(cloud.key to cloud), emptyMap())

        assertNull(result.cloud)
        assertNull(result.transfer)
        assertTrue(GalleryReconciliation.matchedCloudKeys(listOf(result)).isEmpty())
    }

    @Test fun olderUploadWithoutTransferAssociationMatchesByVerifiedBytesAfterMediaStoreIdChanges() {
        val changedId = photo.copy(uri = "content://media/external/images/media/99001", generationModified = 44)
        val contentMatch = GalleryReconciliation.cloudForVerifiedContent(changedId, cloud.sha256, account, chat, listOf(cloud))

        val result = GalleryReconciliation.associate(account, chat, changedId, emptyList(), mapOf(cloud.key to cloud), emptyMap(), contentMatch)

        assertEquals(cloud, result.cloud)
        assertEquals(setOf(cloud.key), GalleryReconciliation.matchedCloudKeys(listOf(result)))
    }

    @Test fun differentBytesWithSameNameAndSizeNeverBecomeAContentMatch() {
        val differentFile = photo.copy(uri = "content://media/external/images/media/902")
        val match = GalleryReconciliation.cloudForVerifiedContent(differentFile, "cd".repeat(32), account, chat, listOf(cloud))

        assertNull(match)
        val result = GalleryReconciliation.associate(account, chat, differentFile, emptyList(), mapOf(cloud.key to cloud), emptyMap(), match)
        assertNull(result.cloud)
    }

    @Test fun contentMatchesRemainScopedToAccountAndDestination() {
        val wrongAccount = cloud.copy(accountId = account + 1)
        val wrongDestination = cloud.copy(chatId = chat - 1)

        assertNull(GalleryReconciliation.cloudForVerifiedContent(photo, cloud.sha256, account, chat, listOf(wrongAccount)))
        assertNull(GalleryReconciliation.cloudForVerifiedContent(photo, cloud.sha256, account, chat, listOf(wrongDestination)))
    }

    @Test fun changedMediaStoreGenerationCanMatchOnlyWhenCurrentBytesStillMatch() {
        val changedGeneration = photo.copy(generationModified = photo.generationModified + 1)
        assertEquals(cloud, GalleryReconciliation.cloudForVerifiedContent(changedGeneration, cloud.sha256, account, chat, listOf(cloud)))
        assertNull(GalleryReconciliation.cloudForVerifiedContent(changedGeneration, "ef".repeat(32), account, chat, listOf(cloud)))
    }

    @Test fun reconciliationHasNoGalleryPositionCutoff() {
        val photos = (0..700).map { index -> photo.copy(uri = "content://media/external/images/media/$index") }
        val latePhoto = photos[650]
        val matched = GalleryReconciliation.cloudForVerifiedContent(latePhoto, cloud.sha256, account, chat, listOf(cloud))
        val result = GalleryReconciliation.associate(account, chat, latePhoto, emptyList(), mapOf(cloud.key to cloud), emptyMap(), matched)

        assertEquals(cloud, result.cloud)
        assertEquals(setOf(cloud.key), GalleryReconciliation.matchedCloudKeys(listOf(result)))
    }

    @Test fun unmatchedMediaRetainsSafePhoneOnlyAndCloudOnlyStates() {
        val phoneOnly = GalleryReconciliation.associate(account, chat, photo, emptyList(), emptyMap(), emptyMap())
        val cloudOnly = listOf(cloud).filter { it.key !in GalleryReconciliation.matchedCloudKeys(listOf(phoneOnly)) }

        assertNull(phoneOnly.cloud)
        assertEquals(listOf(cloud), cloudOnly)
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
