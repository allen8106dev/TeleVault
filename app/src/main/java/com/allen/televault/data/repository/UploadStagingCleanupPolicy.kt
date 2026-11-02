package com.allen.televault.data.repository

import com.allen.televault.domain.model.TransferDirection
import com.allen.televault.domain.model.TransferState

internal object UploadStagingCleanupPolicy {
    fun canDelete(direction: String, state: String): Boolean =
        direction == TransferDirection.UPLOAD.name && state == TransferState.COMPLETED.name
}
