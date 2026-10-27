package com.allen.televault.data.local

import com.allen.televault.domain.model.BackupPolicy
import com.allen.televault.domain.model.DevicePhoto

data class GalleryAssociation(
    val cloud: CloudFileEntity? = null,
    val transfer: TransferEntity? = null,
    val changedSinceBackup: Boolean = false,
)

/** Resolves one MediaStore item against durable, verified upload history and the cloud index. */
object GalleryReconciliation {
    fun matchedCloudKeys(associations: List<GalleryAssociation>): Set<String> =
        associations.mapNotNull { it.cloud?.key }.toSet()

    fun indexUploads(account: Long, chat: Long, uploads: List<GalleryTransferRecord>): Map<String, List<GalleryTransferRecord>> =
        uploads.asSequence().filter { row -> row.transfer.accountId == account && row.transfer.chatId == chat && row.transfer.direction == "UPLOAD" }
            .groupBy { it.transfer.sourceUri }

    /** A cryptographic content match is independent of MediaStore IDs and historical transfer rows. */
    fun cloudForVerifiedContent(photo: DevicePhoto, localSha256: String?, account: Long, chat: Long,
        candidates: Iterable<CloudFileEntity>): CloudFileEntity? {
        if (!hasSha256(localSha256)) return null
        return candidates.firstOrNull { file ->
            file.accountId == account && file.chatId == chat && file.size == photo.size && file.mimeType == photo.mimeType &&
                hasSha256(file.sha256) && file.sha256.equals(localSha256, ignoreCase = true)
        }
    }

    fun associate(
        account: Long,
        chat: Long,
        photo: DevicePhoto,
        uploads: List<GalleryTransferRecord>,
        cloudByKey: Map<String, CloudFileEntity>,
        cloudByIdentity: Map<Pair<String, Long>, CloudFileEntity>,
        verifiedContentMatch: CloudFileEntity? = null,
    ): GalleryAssociation {
        val related = uploads.asSequence().filter {
            it.transfer.accountId == account && it.transfer.chatId == chat && it.transfer.direction == "UPLOAD" && it.transfer.sourceUri == photo.uri
        }.toList()
        return associateRelated(account, chat, photo, related, cloudByKey, cloudByIdentity, verifiedContentMatch)
    }

    fun associateIndexed(
        account: Long,
        chat: Long,
        photo: DevicePhoto,
        uploadsBySourceUri: Map<String, List<GalleryTransferRecord>>,
        cloudByKey: Map<String, CloudFileEntity>,
        cloudByIdentity: Map<Pair<String, Long>, CloudFileEntity>,
        verifiedContentMatch: CloudFileEntity? = null,
    ): GalleryAssociation = associateRelated(account, chat, photo, uploadsBySourceUri[photo.uri].orEmpty(),
        cloudByKey, cloudByIdentity, verifiedContentMatch)

    private fun associateRelated(
        account: Long,
        chat: Long,
        photo: DevicePhoto,
        related: List<GalleryTransferRecord>,
        cloudByKey: Map<String, CloudFileEntity>,
        cloudByIdentity: Map<Pair<String, Long>, CloudFileEntity>,
        verifiedContentMatch: CloudFileEntity?,
    ): GalleryAssociation {
        val identity = BackupPolicy.identity(account, chat, photo)
        val current = related.firstOrNull { it.transfer.id == identity }
        val compatible = related.filter { sameLocalVersion(photo, it, identity) }
        val confirmed = compatible.asSequence()
            .filter { it.transfer.state == "COMPLETED" && !it.transfer.cloudKey.isNullOrBlank() }
            .sortedByDescending { it.transfer.createdAt }
            .mapNotNull { row -> cloudByKey[row.transfer.cloudKey]?.takeIf { cloudConfirms(it, row.transfer, account, chat, photo.size) } }
            .firstOrNull()
            ?: verifiedContentMatch?.takeIf { it.accountId == account && it.chatId == chat && it.size == photo.size &&
                it.mimeType == photo.mimeType && hasSha256(it.sha256) }
            ?: cloudByIdentity[identity to photo.size]?.takeIf {
                it.accountId == account && it.chatId == chat && it.size == photo.size && hasSha256(it.sha256)
            }

        // Prefer the exact current generation so an older failed/successful attempt cannot
        // shadow the state for a MediaStore item that has since changed.
        val operation = current?.transfer ?: compatible.maxByOrNull { it.transfer.createdAt }?.transfer
            ?: related.maxByOrNull { it.transfer.createdAt }?.transfer
        val hadOlderVerifiedVersion = related.any {
            it.transfer.state == "COMPLETED" && !it.transfer.cloudKey.isNullOrBlank() && !sameLocalVersion(photo, it, identity)
        }
        return GalleryAssociation(confirmed, operation, changedSinceBackup = confirmed == null && hadOlderVerifiedVersion)
    }

    private fun sameLocalVersion(photo: DevicePhoto, row: GalleryTransferRecord, identity: String): Boolean {
        val transfer = row.transfer
        if (photo.uri != transfer.sourceUri || photo.size != transfer.totalBytes || photo.mimeType != transfer.mimeType ||
            photo.createdAt != transfer.originalCreatedAt || photo.modifiedAt > transfer.createdAt + 1_000L) return false
        val cleanName = photo.name.replace(Regex("[\\p{Cntrl}/\\\\]"), "_").trim().take(160).takeUnless { it.isBlank() || it in setOf(".", "..") } ?: "file"
        if (transfer.name != cleanName) return false
        if (transfer.id == identity) return true
        // Automatic-backup history carries the exact local-version signature. In particular,
        // generation changes cannot inherit the previous version's cloud badge.
        if (row.candidateSize != null) return row.candidateSize == photo.size &&
            row.candidateModifiedAt == photo.modifiedAt && row.candidateGeneration == photo.generationModified
        // Legacy/manual records without a candidate can only be matched by exposed metadata on
        // API 26-29, where MediaStore generation tracking does not exist.
        return photo.generationModified == 0L
    }

    private fun cloudConfirms(file: CloudFileEntity, transfer: TransferEntity, account: Long, chat: Long, size: Long): Boolean =
        file.accountId == account && file.chatId == chat && file.key == transfer.cloudKey && file.size == size &&
            (transfer.sha256 == null || transfer.sha256 == file.sha256) && hasSha256(file.sha256)

    private fun hasSha256(value: String?): Boolean = value?.matches(Regex("(?i)[0-9a-f]{64}")) == true
}
