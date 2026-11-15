package com.allen.televault.data.local

import com.allen.televault.domain.model.DevicePhoto

/** Pure, fail-closed checks shared by the review flow and its regression tests. */
object FreeUpSpacePolicy {
    /** Button eligibility uses persisted evidence; deletion still needs fresh hash/live checks. */
    fun canOffer(photo: DevicePhoto?, file: CloudFileEntity?, account: Long, chat: Long,
        upload: GalleryTransferRecord?, backupCloudKey: String?, unresolved: Boolean): Boolean {
        if (photo == null || file == null || upload == null || unresolved || account == 0L || chat == 0L) return false
        val transfer = upload.transfer
        return GalleryLocalCopyPolicy.isDeviceMediaUri(photo.uri) && photo.size > 0 &&
            file.accountId == account && file.chatId == chat && file.size == photo.size &&
            file.mimeType == photo.mimeType && isSha256(file.sha256) && backupCloudKey == file.key &&
            transfer.accountId == account && transfer.chatId == chat && transfer.direction == "UPLOAD" &&
            transfer.state == "COMPLETED" && transfer.cloudKey == file.key && transfer.totalBytes == photo.size &&
            transfer.mimeType == photo.mimeType && transfer.sha256.equals(file.sha256, true) &&
            (transfer.sourceUri != photo.uri || photo.modifiedAt <= transfer.createdAt + 1_000L) &&
            uploadSourceVersionMatches(photo, transfer.sourceUri,
                upload.candidateSize, upload.candidateModifiedAt, upload.candidateGeneration)
    }
    enum class SkipReason(val userLabel: String) {
        LOCAL_CHANGED("Local item changed during scan"),
        LOCAL_IDENTITY_UNAVAILABLE("Local item no longer resolves"),
        CLOUD_RECORD_MISSING("No matching cloud record"),
        CLOUD_HASH_UNTRUSTWORTHY("Cloud record has no trustworthy hash"),
        LOCAL_UNREADABLE("Local item could not be read or hashed"),
        HASH_MISMATCH("Local and cloud hashes differ"),
        AMBIGUOUS_MATCH("More than one cloud record matches"),
        ACCOUNT_DESTINATION_MISMATCH("Account or destination changed"),
        UNRESOLVED_UPLOAD("Upload is still unresolved"),
        RETAINED_COPY_MISSING("No retained verified copy is available"),
        RETAINED_COPY_INVALID("Retained copy no longer matches"),
        CLOUD_MESSAGE_UNAVAILABLE("Telegram message is unavailable"),
        CLOUD_METADATA_MISMATCH("Telegram message metadata changed"),
        PERMISSION_OR_NETWORK("Permission or network check failed"),
        OTHER("Another verification check failed"),
    }

    data class MatchResult(val file: CloudFileEntity?, val reason: SkipReason?)

    data class DeletionSummary(val removed: Int, val failed: Int, val uncertain: Int, val estimatedBytes: Long, val cancelled: Boolean)

    fun selectedBatch(eligible: List<VaultPhotoCandidate>, selectedUris: Set<String>, maximum: Int = 100): List<VaultPhotoCandidate> =
        eligible.filter { it.uri in selectedUris }.take(maximum.coerceAtLeast(0))

    fun estimatedBytes(eligible: List<VaultPhotoCandidate>): Long = eligible.sumOf { it.size.coerceAtLeast(0) }

    /** A null probe means MediaStore state was inaccessible and must never count as success. */
    fun deletionSummary(approved: Boolean, uris: List<String>, sizes: List<Long>, exists: Map<String, Boolean?>): DeletionSummary {
        if (!approved) return DeletionSummary(0, 0, 0, 0, cancelled = true)
        if (uris.isEmpty() || uris.size != sizes.size) return DeletionSummary(0, 0, uris.size, 0, cancelled = false)
        var removed = 0
        var failed = 0
        var uncertain = 0
        var bytes = 0L
        uris.forEachIndexed { index, uri ->
            when (exists[uri]) {
                false -> { removed++; bytes += sizes[index].coerceAtLeast(0) }
                true -> failed++
                null -> uncertain++
            }
        }
        return DeletionSummary(removed, failed, uncertain, bytes, cancelled = false)
    }

    data class VaultPhotoCandidate(val uri: String, val size: Long)

    /** Manual uploads have no backup-candidate row; their exact URI plus fresh staged hash is the version evidence. */
    fun candidateVersionMatches(photo: DevicePhoto, candidateSize: Long?, candidateModifiedAt: Long?, candidateGeneration: Long?): Boolean {
        val generationMatches = candidateGeneration == null || candidateGeneration == 0L || photo.generationModified == 0L ||
            candidateGeneration == photo.generationModified
        return (candidateSize == null || candidateSize == photo.size) &&
            (candidateModifiedAt == null || candidateModifiedAt == photo.modifiedAt) && generationMatches
    }

    /** Restored copies get a new MediaStore URI; their fresh digest is checked against cloud evidence separately. */
    fun uploadSourceVersionMatches(photo: DevicePhoto, uploadSourceUri: String, candidateSize: Long?,
        candidateModifiedAt: Long?, candidateGeneration: Long?): Boolean =
        uploadSourceUri != photo.uri || candidateVersionMatches(photo, candidateSize, candidateModifiedAt, candidateGeneration)

    fun uniqueCloudMatch(photo: DevicePhoto, localHash: String?, account: Long, chat: Long,
        candidates: Iterable<CloudFileEntity>): CloudFileEntity? {
        if (!isSha256(localHash)) return null
        val matches = candidates.filter { file ->
            file.accountId == account && file.chatId == chat && file.size == photo.size &&
                file.mimeType == photo.mimeType && isSha256(file.sha256) && file.sha256.equals(localHash, true)
        }
        return matches.singleOrNull()
    }

    fun diagnoseCloudMatch(photo: DevicePhoto, localHash: String?, account: Long, chat: Long,
        candidates: Iterable<CloudFileEntity>): MatchResult {
        val all = candidates.toList()
        val shapeMatches = all.filter { it.size == photo.size && it.mimeType == photo.mimeType }
        val scoped = shapeMatches.filter { it.accountId == account && it.chatId == chat }
        if (scoped.isEmpty() && isSha256(localHash) && shapeMatches.any {
                isSha256(it.sha256) && it.sha256.equals(localHash, true) })
            return MatchResult(null, SkipReason.ACCOUNT_DESTINATION_MISMATCH)
        if (scoped.isEmpty()) return MatchResult(null, SkipReason.CLOUD_RECORD_MISSING)
        val hashed = scoped.filter { isSha256(it.sha256) }
        if (hashed.isEmpty()) return MatchResult(null, SkipReason.CLOUD_HASH_UNTRUSTWORTHY)
        if (!isSha256(localHash)) return MatchResult(null, SkipReason.LOCAL_UNREADABLE)
        val matches = hashed.filter { it.sha256.equals(localHash, true) }
        return when (matches.size) {
            0 -> MatchResult(null, SkipReason.HASH_MISMATCH)
            1 -> MatchResult(matches.single(), null)
            else -> MatchResult(null, SkipReason.AMBIGUOUS_MATCH)
        }
    }

    /** Message identity and caption metadata are durable; TDLib's numeric file ID is refreshable. */
    fun refreshedReference(expected: CloudFileEntity, live: com.allen.televault.domain.model.CloudFile): CloudFileEntity? {
        if (expected.accountId != live.accountId || expected.chatId != live.chatId || expected.messageId != live.messageId ||
            expected.id != live.id || expected.size != live.size || expected.mimeType != live.mimeType ||
            !isSha256(expected.sha256) || !live.sha256.equals(expected.sha256, true)) return null
        return expected.copy(telegramFileId = live.telegramFileId)
    }

    fun exactLiveEvidence(expected: CloudFileEntity, live: com.allen.televault.domain.model.CloudFile,
        localHash: String, evidenceSize: Long, evidenceHash: String?, unresolvedUpload: Boolean): Boolean =
        !unresolvedUpload && isSha256(localHash) && expected.size == evidenceSize &&
            expected.accountId == live.accountId && expected.chatId == live.chatId &&
            expected.messageId == live.messageId && expected.id == live.id &&
            expected.telegramFileId == live.telegramFileId && expected.size == live.size &&
            expected.mimeType == live.mimeType && isSha256(expected.sha256) &&
            expected.sha256.equals(localHash, true) && live.sha256.equals(expected.sha256, true) &&
            evidenceHash.equals(localHash, true)

    private fun isSha256(value: String?): Boolean = value?.matches(Regex("(?i)[0-9a-f]{64}")) == true
}
