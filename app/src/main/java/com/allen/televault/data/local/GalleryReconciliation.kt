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

    fun associate(
        account: Long,
        chat: Long,
        photo: DevicePhoto,
        uploads: List<GalleryTransferRecord>,
        cloudByKey: Map<String, CloudFileEntity>,
        cloudByIdentity: Map<Pair<String, Long>, CloudFileEntity>,
    ): GalleryAssociation {
        val identity = BackupPolicy.identity(account, chat, photo)
        val related = uploads.asSequence().filter {
            val transfer = it.transfer
            transfer.accountId == account && transfer.chatId == chat && transfer.direction == "UPLOAD" && transfer.sourceUri == photo.uri
        }.toList()
        val current = related.firstOrNull { it.transfer.id == identity }
        val compatible = related.filter { sameLocalVersion(photo, it, identity) }
        val confirmed = compatible.asSequence()
            .filter { it.transfer.state == "COMPLETED" && !it.transfer.cloudKey.isNullOrBlank() }
            .sortedByDescending { it.transfer.createdAt }
            .mapNotNull { row -> cloudByKey[row.transfer.cloudKey]?.takeIf { cloudConfirms(it, row.transfer, account, chat, photo.size) } }
            .firstOrNull()
            ?: cloudByIdentity[identity to photo.size]?.takeIf {
                it.accountId == account && it.chatId == chat && it.size == photo.size && !it.sha256.isNullOrBlank()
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
            (transfer.sha256 == null || transfer.sha256 == file.sha256) && !file.sha256.isNullOrBlank()
}
