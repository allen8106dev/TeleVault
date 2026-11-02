package com.allen.televault

import com.allen.televault.data.repository.UploadStagingCleanupPolicy
import com.allen.televault.domain.model.TransferDirection
import com.allen.televault.domain.model.TransferState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadStagingCleanupPolicyTest {
    @Test fun removesOnlyCompletedUploadCopies() {
        assertTrue(UploadStagingCleanupPolicy.canDelete(TransferDirection.UPLOAD.name, TransferState.COMPLETED.name))
    }

    @Test fun preservesActiveFailedAndAmbiguousUploadCopies() {
        listOf(TransferState.QUEUED, TransferState.PREPARING, TransferState.UPLOADING, TransferState.VERIFYING,
            TransferState.FAILED, TransferState.CANCELLED).forEach { state ->
            assertFalse(UploadStagingCleanupPolicy.canDelete(TransferDirection.UPLOAD.name, state.name))
        }
    }

    @Test fun neverTreatsCompletedDownloadsAsUploadStaging() {
        assertFalse(UploadStagingCleanupPolicy.canDelete(TransferDirection.DOWNLOAD.name, TransferState.COMPLETED.name))
    }
}
