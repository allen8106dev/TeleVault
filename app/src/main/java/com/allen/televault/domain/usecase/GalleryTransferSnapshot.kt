package com.allen.televault.domain.usecase

import com.allen.televault.data.local.TransferEntity

/** Transfer fields that affect gallery badges, excluding high frequency byte progress. */
object GalleryTransferSnapshot {
    fun forBadges(rows: List<TransferEntity>): List<TransferEntity> =
        rows.map { if (it.transferredBytes == 0L) it else it.copy(transferredBytes = 0) }
}
