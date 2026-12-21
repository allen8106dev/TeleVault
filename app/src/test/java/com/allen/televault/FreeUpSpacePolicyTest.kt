package com.allen.televault

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.FreeUpSpacePolicy
import com.allen.televault.data.local.GalleryAssociation
import com.allen.televault.data.local.GalleryReconciliation
import com.allen.televault.data.local.GalleryTransferRecord
import com.allen.televault.data.local.TransferEntity
import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.data.local.GallerySelectable
import com.allen.televault.feature.home.VaultViewModel
import org.junit.Assert.*
import org.junit.Test

class FreeUpSpacePolicyTest {
    private val hash = "ab".repeat(32)
    private val photo = DevicePhoto("content://media/external/images/media/12", "family.jpg", "image/jpeg", 1, 42, 2, "Trips", 9)
    private val row = CloudFileEntity("7:-100:55", "upload-1", 7, -100, 55, 88, "family.jpg", "image/jpeg",
        42, 1, 2, hash, localPath = "/verified/copy")
    private val live = CloudFile("upload-1", 7, -100, 55, 88, "family.jpg", "image/jpeg", 42, 1, 2, hash)

    @Test fun completedScanCoversRestoredTilesWithoutCloudLinksButRejectsStaleOrMixedSelections() {
        val restored = photo.copy(uri = "content://media/external/images/media/99")
        val verified = listOf(photo, restored).map { VaultViewModel.FreeSpaceItem(it, row, hash) }
        val scan = VaultViewModel.FreeSpaceState(scanId = 4, eligible = verified, result = "Analysis complete.")
        val tiles = verified.map { GallerySelectable(it.photo.uri, it.photo.size, deviceUri = it.photo.uri) }
        fun covered(items: List<GallerySelectable> = tiles, second: DevicePhoto = restored,
            file: CloudFileEntity = row, request: Long = 4, account: Long = 7, chat: Long = -100,
            state: VaultViewModel.FreeSpaceState = scan) =
            state.coversSelection(request, items, mapOf(photo.uri to photo, restored.uri to second),
                mapOf(file.key to file), account, chat)
        assertTrue(covered())
        assertTrue(covered(tiles.takeLast(1), file = row.copy(telegramFileId = 999)))
        assertFalse(covered(emptyList()))
        assertFalse(covered(tiles + GallerySelectable("cloud", 42, cloudKey = row.key)))
        assertFalse(covered(tiles + GallerySelectable("extra", 42, deviceUri = "unverified")))
        assertFalse(covered(second = restored.copy(modifiedAt = 200)))
        assertFalse(covered(file = row.copy(sha256 = "cd".repeat(32))))
        assertFalse(covered(request = 3))
        assertFalse(covered(account = 8))
        assertFalse(covered(chat = -200))
        assertFalse(covered(state = scan.copy(scanning = true)))
    }

    private fun evidence() = GalleryTransferRecord(TransferEntity("upload-1", 7, -100, "UPLOAD", "COMPLETED",
        photo.name, photo.uri, photo.mimeType, photo.size, cloudKey = row.key, sha256 = hash, createdAt = 50),
        photo.size, photo.modifiedAt, photo.generationModified)

    @Test fun freeUpButtonRequiresBothLocalMediaAndCompletedBackupEvidence() {
        val proof = evidence()
        assertTrue(FreeUpSpacePolicy.canOffer(photo, row, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(null, row, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, null, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100, null, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100, proof, null, false))
    }

    @Test fun freeUpButtonRejectsPrivateCachesOtherAccountsAndDestinations() {
        val proof = evidence()
        assertFalse(FreeUpSpacePolicy.canOffer(photo.copy(uri = "file:///private/cached.jpg"), row, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 8, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -200, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 0, 0, proof, row.key, false))
    }

    @Test fun freeUpButtonRejectsUnresolvedOrFailedUploadsAndUntrustworthyHashes() {
        val proof = evidence()
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100, proof, row.key, true))
        for (state in listOf("UPLOADING", "VERIFYING", "FAILED", "CANCELLED")) {
            assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100,
                proof.copy(transfer = proof.transfer.copy(state = state)), row.key, false))
        }
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row.copy(sha256 = "bad"), 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100,
            proof.copy(transfer = proof.transfer.copy(sha256 = "cd".repeat(32))), row.key, false))
    }

    @Test fun freeUpButtonRejectsChangedLocalVersionsAndMissingMatchingBackupRecord() {
        val proof = evidence()
        assertFalse(FreeUpSpacePolicy.canOffer(photo.copy(modifiedAt = 3), row, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo.copy(generationModified = 10), row, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo.copy(size = 43), row, 7, -100, proof, row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100, proof, "other-backup", false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo.copy(modifiedAt = 2_000), row, 7, -100,
            proof.copy(candidateModifiedAt = null, candidateSize = null, candidateGeneration = null), row.key, false))
    }

    @Test fun restoredPublicCopyCanOfferVerificationWithoutTreatingACacheAsAnOriginal() {
        assertTrue(FreeUpSpacePolicy.canOffer(photo.copy(uri = "content://media/external/images/media/999"),
            row, 7, -100, evidence(), row.key, false))
        assertFalse(FreeUpSpacePolicy.canOffer(photo, row, 7, -100,
            evidence().copy(transfer = evidence().transfer.copy(direction = "DOWNLOAD")), row.key, false))
    }

    @Test fun exactScopedHashAndSizeAreRequiredForUniqueMatch() {
        assertEquals(row, FreeUpSpacePolicy.uniqueCloudMatch(photo, hash, 7, -100, listOf(row)))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, "cd".repeat(32), 7, -100, listOf(row)))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo.copy(size = 43), hash, 7, -100, listOf(row)))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, hash, 8, -100, listOf(row)))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, hash, 7, -200, listOf(row)))
    }

    @Test fun ambiguousAndUntrustworthyMatchesAreSkipped() {
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, hash, 7, -100, listOf(row, row.copy(key = "duplicate"))))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, "filename-only", 7, -100, listOf(row.copy(sha256 = null))))
        assertNull(FreeUpSpacePolicy.uniqueCloudMatch(photo, hash, 7, -100, listOf(row.copy(sha256 = "not-a-hash"))))
    }

    @Test fun liveReferenceRetainedBytesAndNoActiveUploadAreAllRequired() {
        assertTrue(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 42, hash, unresolvedUpload = false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live.copy(messageId = 56), hash, 42, hash, false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live.copy(telegramFileId = 89), hash, 42, hash, false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 41, hash, false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 42, "cd".repeat(32), false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 42, hash, unresolvedUpload = true))
    }

    @Test fun diagnosticMatchIdentifiesMissingHashWrongDestinationAmbiguityAndChangedLocalBytes() {
        fun reason(records: List<CloudFileEntity>, digest: String? = hash) =
            FreeUpSpacePolicy.diagnoseCloudMatch(photo, digest, 7, -100, records).reason
        assertEquals(FreeUpSpacePolicy.SkipReason.CLOUD_RECORD_MISSING, reason(emptyList()))
        assertEquals(FreeUpSpacePolicy.SkipReason.CLOUD_HASH_UNTRUSTWORTHY, reason(listOf(row.copy(sha256 = null))))
        assertEquals(FreeUpSpacePolicy.SkipReason.ACCOUNT_DESTINATION_MISMATCH, reason(listOf(row.copy(chatId = -200))))
        assertEquals(FreeUpSpacePolicy.SkipReason.AMBIGUOUS_MATCH, reason(listOf(row, row.copy(key = "duplicate"))))
        assertEquals(FreeUpSpacePolicy.SkipReason.HASH_MISMATCH, reason(listOf(row), "cd".repeat(32)))
        assertEquals(FreeUpSpacePolicy.SkipReason.LOCAL_UNREADABLE, reason(listOf(row), null))
    }

    @Test fun staleTelegramFileIdCanRefreshOnlyWhenDurableMessageAndContentStillMatch() {
        val refreshedLive = live.copy(telegramFileId = 999)
        val updated = requireNotNull(FreeUpSpacePolicy.refreshedReference(row, refreshedLive))
        assertEquals(999, updated.telegramFileId)
        assertTrue(FreeUpSpacePolicy.exactLiveEvidence(updated, refreshedLive, hash, 42, hash, false))
        assertNull(FreeUpSpacePolicy.refreshedReference(row, refreshedLive.copy(messageId = 56)))
        assertNull(FreeUpSpacePolicy.refreshedReference(row, refreshedLive.copy(sha256 = "cd".repeat(32))))
        assertNull(FreeUpSpacePolicy.refreshedReference(row, refreshedLive.copy(id = "other")))
    }

    @Test fun completedUploadHistoryAndFreeSpaceUseTheSameVerifiedCloudAssociation() {
        val transfer = TransferEntity(id = "upload-1", accountId = 7, chatId = -100, direction = "UPLOAD",
            state = "COMPLETED", name = "family.jpg", sourceUri = photo.uri, mimeType = photo.mimeType,
            totalBytes = photo.size, cloudKey = row.key, sha256 = hash, originalCreatedAt = photo.createdAt)
        val association = GalleryReconciliation.associate(7, -100, photo,
            listOf(GalleryTransferRecord(transfer, photo.size, photo.modifiedAt, photo.generationModified)),
            mapOf(row.key to row), emptyMap())
        assertEquals(row.key, association.cloud?.key)
        // Free up space uses the content hash and scoped cloud metadata, not gallery display state.
        assertEquals(row, FreeUpSpacePolicy.diagnoseCloudMatch(photo, hash, 7, -100, listOf(row)).file)
    }

    @Test fun uploadStillPendingAndLocalChangedSinceVerificationAreNotEligible() {
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 42, hash, unresolvedUpload = true))
        assertEquals(FreeUpSpacePolicy.SkipReason.HASH_MISMATCH,
            FreeUpSpacePolicy.diagnoseCloudMatch(photo, "cd".repeat(32), 7, -100, listOf(row)).reason)
    }

    @Test fun completedUploadHashEvidenceCanQualifyWithoutRetainedDownload() {
        // The independent evidence here is the hash and size captured by the completed upload.
        assertTrue(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 42, hash, unresolvedUpload = false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 41, hash, unresolvedUpload = false))
        assertFalse(FreeUpSpacePolicy.exactLiveEvidence(row, live, hash, 42, "cd".repeat(32), unresolvedUpload = false))
    }

    @Test fun manualUploadWithoutBackupCandidateUsesExactUriAndFreshHashEvidence() {
        assertTrue(FreeUpSpacePolicy.candidateVersionMatches(photo, null, null, null))
        assertTrue(FreeUpSpacePolicy.candidateVersionMatches(photo, photo.size, photo.modifiedAt, 0))
        assertFalse(FreeUpSpacePolicy.candidateVersionMatches(photo, photo.size + 1, photo.modifiedAt, 0))
        assertFalse(FreeUpSpacePolicy.candidateVersionMatches(photo, photo.size, photo.modifiedAt + 1, 0))
        assertFalse(FreeUpSpacePolicy.candidateVersionMatches(photo, photo.size, photo.modifiedAt, photo.generationModified + 1))
    }

    @Test fun restoredCopyCanReuseCompletedUploadEvidenceButOriginalUriStillChecksItsSnapshot() {
        assertTrue(FreeUpSpacePolicy.uploadSourceVersionMatches(photo, "content://media/external/images/media/99",
            photo.size + 1, photo.modifiedAt + 1, photo.generationModified + 1))
        assertTrue(FreeUpSpacePolicy.uploadSourceVersionMatches(photo, photo.uri,
            photo.size, photo.modifiedAt, photo.generationModified))
        assertFalse(FreeUpSpacePolicy.uploadSourceVersionMatches(photo, photo.uri,
            photo.size + 1, photo.modifiedAt, photo.generationModified))
    }

    @Test fun reviewEstimateAndDeletionResultsUseOnlySelectedVerifiedItemsAndActualMediaStoreState() {
        val eligible = listOf(FreeUpSpacePolicy.VaultPhotoCandidate("a", 100),
            FreeUpSpacePolicy.VaultPhotoCandidate("b", 200), FreeUpSpacePolicy.VaultPhotoCandidate("c", 300))
        val selected = FreeUpSpacePolicy.selectedBatch(eligible, setOf("a", "b", "unknown"))
        assertEquals(listOf("a", "b"), selected.map { it.uri })
        assertEquals(300L, FreeUpSpacePolicy.estimatedBytes(selected))
        assertEquals(100, FreeUpSpacePolicy.selectedBatch((1..150).map { FreeUpSpacePolicy.VaultPhotoCandidate("$it", it.toLong()) },
            (1..150).map { "$it" }.toSet(), maximum = 100).size)

        val cancelled = FreeUpSpacePolicy.deletionSummary(false, listOf("a"), listOf(100), mapOf("a" to false))
        assertEquals(0, cancelled.removed)
        assertEquals(0L, cancelled.estimatedBytes)
        assertTrue(cancelled.cancelled)
        val partial = FreeUpSpacePolicy.deletionSummary(true, listOf("a", "b", "c"), listOf(100, 200, 300),
            mapOf("a" to false, "b" to true, "c" to null))
        assertEquals(1, partial.removed)
        assertEquals(1, partial.failed)
        assertEquals(1, partial.uncertain)
        assertEquals(100L, partial.estimatedBytes)
    }
}
