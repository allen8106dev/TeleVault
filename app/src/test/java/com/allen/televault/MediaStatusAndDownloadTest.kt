package com.allen.televault

import com.allen.televault.data.local.*
import com.allen.televault.domain.model.DevicePhoto
import org.junit.Assert.*
import org.junit.Test

class MediaStatusAndDownloadTest {
    private val account = 7L
    private val chat = -100L
    private val photo = DevicePhoto(
        uri = "content://media/external/images/media/101",
        name = "IMG_101.jpg",
        mimeType = "image/jpeg",
        createdAt = 1_700_000_000_000,
        size = 50_000,
        modifiedAt = 1_700_000_100_000,
        generationModified = 10,
    )
    private val cloud = CloudFileEntity(
        key = "$account:$chat:2001", id = "cloud-2001", accountId = account, chatId = chat,
        messageId = 2001, telegramFileId = 77, name = photo.name, mimeType = photo.mimeType,
        size = photo.size, createdAt = photo.createdAt, uploadedAt = 1_700_000_200_000,
        sha256 = "12".repeat(32),
    )

    @Test
    fun onlyMediaStoreCopiesAreCountedAsDeviceGalleryMedia() {
        assertTrue(GalleryLocalCopyPolicy.isDeviceMediaUri("content://media/external/images/media/505"))
        assertFalse(GalleryLocalCopyPolicy.isDeviceMediaUri("/data/user/0/com.allen.televault/files/downloads/7_-100_2001/photo.jpg"))
        assertFalse(GalleryLocalCopyPolicy.isDeviceMediaUri("content://com.android.providers.downloads.documents/document/505"))
        assertFalse(GalleryLocalCopyPolicy.isDeviceMediaUri(null))
    }

    @Test
    fun fourLocalAndCloudStatusCombinationsFollowSpecificationTable() {
        // Table:
        // Local: Yes, Cloud: No  -> Indicator: No logo
        // Local: Yes, Cloud: Yes -> Indicator: Cloud logo only
        // Local: No,  Cloud: Yes -> Indicator: Cloud logo
        // Local: No,  Cloud: No  -> Indicator: No logo

        // 1. Local only
        assertEquals(MediaStorageIndicator.NONE, MediaStatusPolicy.storageIndicator(hasLocal = true, hasVerifiedCloud = false))
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = true, hasVerifiedCloud = false))

        // 2. Local & Verified Cloud
        assertEquals(MediaStorageIndicator.CLOUD, MediaStatusPolicy.storageIndicator(hasLocal = true, hasVerifiedCloud = true))
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = true, hasVerifiedCloud = true))

        // 3. Cloud only
        assertEquals(MediaStorageIndicator.CLOUD, MediaStatusPolicy.storageIndicator(hasLocal = false, hasVerifiedCloud = true))
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = false, hasVerifiedCloud = true))

        // 4. Neither (empty placeholder)
        assertEquals(MediaStorageIndicator.NONE, MediaStatusPolicy.storageIndicator(hasLocal = false, hasVerifiedCloud = false))
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = false, hasVerifiedCloud = false))
    }

    @Test
    fun localOnlyMediaRemainsLogoFree() {
        // Media present on device with no cloud backup has no cloud association and no logo
        val association = GalleryReconciliation.associate(account, chat, photo, emptyList(), emptyMap(), emptyMap())
        assertNull(association.cloud)
        assertEquals(MediaStorageIndicator.NONE, MediaStatusPolicy.storageIndicator(hasLocal = true, hasVerifiedCloud = association.cloud != null))
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = true, hasVerifiedCloud = association.cloud != null))
    }

    @Test
    fun pendingAndFailedUploadsDoNotDisplayCloudLogo() {
        val nonCompletedStates = listOf("QUEUED", "PREPARING", "UPLOADING", "VERIFYING", "FAILED", "CANCELLED")
        for (state in nonCompletedStates) {
            val transfer = TransferEntity(
                id = "transfer-$state", accountId = account, chatId = chat, direction = "UPLOAD",
                state = state, name = photo.name, sourceUri = photo.uri, mimeType = photo.mimeType,
                totalBytes = photo.size, cloudKey = cloud.key, sha256 = cloud.sha256,
                createdAt = photo.modifiedAt + 1_000, originalCreatedAt = photo.createdAt,
            )
            val record = GalleryTransferRecord(transfer, photo.size, photo.modifiedAt, photo.generationModified)
            val association = GalleryReconciliation.associate(account, chat, photo, listOf(record), mapOf(cloud.key to cloud), emptyMap())

            assertNull("State $state should not confirm a cloud backup", association.cloud)
            val indicator = MediaStatusPolicy.storageIndicator(hasLocal = true, hasVerifiedCloud = association.cloud != null)
            assertEquals("State $state must display no logo", MediaStorageIndicator.NONE, indicator)
        }
    }

    @Test
    fun completedUploadDisplaysCloudLogoOnly() {
        val transfer = TransferEntity(
            id = "transfer-completed", accountId = account, chatId = chat, direction = "UPLOAD",
            state = "COMPLETED", name = photo.name, sourceUri = photo.uri, mimeType = photo.mimeType,
            totalBytes = photo.size, cloudKey = cloud.key, sha256 = cloud.sha256,
            createdAt = photo.modifiedAt + 1_000, originalCreatedAt = photo.createdAt,
        )
        val record = GalleryTransferRecord(transfer, photo.size, photo.modifiedAt, photo.generationModified)
        val association = GalleryReconciliation.associate(account, chat, photo, listOf(record), mapOf(cloud.key to cloud), emptyMap())

        assertNotNull(association.cloud)
        assertEquals(MediaStorageIndicator.CLOUD, MediaStatusPolicy.storageIndicator(hasLocal = true, hasVerifiedCloud = association.cloud != null))
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = true, hasVerifiedCloud = association.cloud != null))
    }

    @Test
    fun downloadingCloudOnlyItemCorrectlyUpdatesLocalAvailabilityAndDeduplicates() {
        // Initially, file exists in cloud with no local copy
        val cloudOnlyFile = cloud.copy(localPath = null)
        assertTrue(cloudOnlyFile.localPath.isNullOrBlank())

        // Simulated download saving to device storage (MediaStore content URI)
        val savedDeviceUri = "content://media/external/images/media/505"
        val downloadedFile = cloudOnlyFile.copy(localPath = savedDeviceUri)
        assertEquals(savedDeviceUri, downloadedFile.localPath)

        // The device photo now exists in MediaStore
        val downloadedPhoto = photo.copy(uri = savedDeviceUri)

        // Reconcile via verified localPath
        val matchesFromDownloaded = listOf(downloadedFile).filter { GalleryLocalCopyPolicy.isDeviceMediaUri(it.localPath) }
            .associate { it.localPath!! to it }

        val contentMatch = matchesFromDownloaded[downloadedPhoto.uri]
        assertNotNull(contentMatch)
        assertEquals(downloadedFile.key, contentMatch?.key)

        val association = GalleryReconciliation.associate(
            account = account,
            chat = chat,
            photo = downloadedPhoto,
            uploads = emptyList(),
            cloudByKey = mapOf(downloadedFile.key to downloadedFile),
            cloudByIdentity = emptyMap(),
            verifiedContentMatch = contentMatch,
        )

        // After download, local item is associated with cloud
        assertNotNull(association.cloud)
        val matchedKeys = GalleryReconciliation.matchedCloudKeys(listOf(association))
        assertTrue(downloadedFile.key in matchedKeys)

        // Deduplication: cloud-only item is excluded from standalone cloud list because it is matched
        val unassociatedCloudFiles = listOf(downloadedFile).filter { it.key !in matchedKeys }
        assertTrue("Cloud file must not be duplicated as standalone cloud entry once downloaded", unassociatedCloudFiles.isEmpty())

        // Media status for the downloaded local item is Cloud logo only
        val indicator = MediaStatusPolicy.storageIndicator(hasLocal = true, hasVerifiedCloud = association.cloud != null)
        assertEquals(MediaStorageIndicator.CLOUD, indicator)
        assertFalse(MediaStatusPolicy.showPhoneLogo(hasLocal = true, hasVerifiedCloud = association.cloud != null))
    }

    @Test
    fun removingLocalCopyPreservesCloudStatus() {
        // When local file is deleted from device, it is no longer in galleryDevice
        val savedDeviceUri = "content://media/external/images/media/505"
        val downloadedFile = cloud.copy(localPath = savedDeviceUri)

        // MediaStore no longer has this URI
        val remainingLocalPhotos = emptyList<DevicePhoto>()
        val localAssociations = remainingLocalPhotos.map {
            GalleryReconciliation.associate(account, chat, it, emptyList(), mapOf(downloadedFile.key to downloadedFile), emptyMap())
        }
        val matchedKeys = GalleryReconciliation.matchedCloudKeys(localAssociations)

        // The cloud file is not in matchedKeys, so it appears in the cloud list
        val cloudVisible = listOf(downloadedFile).filter { it.key !in matchedKeys }
        assertEquals(1, cloudVisible.size)
        assertEquals(downloadedFile.key, cloudVisible.first().key)

        // Cloud status is preserved and shows cloud logo
        val indicator = MediaStatusPolicy.storageIndicator(hasLocal = false, hasVerifiedCloud = true)
        assertEquals(MediaStorageIndicator.CLOUD, indicator)
    }
}
