package com.allen.televault.data.repository
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.work.*
import androidx.core.net.toUri
import coil3.SingletonImageLoader
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.domain.model.*
import com.allen.televault.domain.repository.CloudStorageProvider
import com.allen.televault.domain.usecase.CloudIndexStore
import com.allen.televault.domain.usecase.RebuildCloudIndex
import com.allen.televault.domain.usecase.FindVerifiedDuplicate
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import javax.inject.Inject
private class DeviceDownloadSaveException(stage: String, cause: Throwable) : Exception("Download failed while $stage.", cause)
private class DownloadIoStageException(stage: String, cause: Throwable) : Exception("Download failed while $stage.", cause)
@Singleton
class VaultRepository @Inject constructor(
@param:ApplicationContext private val context: Context,
val provider: CloudStorageProvider,
private val dao: VaultDao,
private val preferences: VaultPreferences,
private val media: DeviceMediaRepository,) {
    val destination = MutableStateFlow<Destination?>(null)
    private val operationGate = BoundedOperationGate(maxConcurrent = 1)
    private val transfers get() = WorkManager.getInstance(context)
    private val mediaCache = VerifiedMediaCache(File(context.cacheDir, "verified_media"))
    private val thumbnailCache = CloudThumbnailCache(File(context.cacheDir, "cloud_thumbnails"))
    private val cloudMedia = CloudMediaRepository(context, provider, dao, preferences, operationGate,
    mediaCache, thumbnailCache, ::persistCooldown, ::verifiedRetainedDownload)
    private val cloudFolders = CloudFolderRepository(provider, dao, destination, operationGate, ::bootCount)
    private val cloudCatalog = CloudCatalogRepository(dao, provider, operationGate, { destination.value?.id }, ::bootCount)
    private val cloudIndex = CloudIndexRepository(provider, dao, operationGate, cloudFolders)
    private val cloudDestination = CloudDestinationRepository(context, provider, preferences, destination, cloudFolders)
    suspend fun thumbnail(file: CloudFileEntity, allowFullFallback: Boolean): File? =
        withContext(Dispatchers.IO) { cloudMedia.thumbnail(file, allowFullFallback) }
    private suspend fun persistCooldown(account: Long, retryAfterSeconds: Long?) {
        val key = "cooldown_$account"
        val value = retryAfterSeconds?.let { BackupCooldown.extend(dao.metadata(key)?.value, it,
            System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount()) } ?: "unknown"
        dao.metadata(AppMetadataEntity(key, value))
    }
    suspend fun requirePeopleCloudAccess(account: Long, chat: Long) {
        check(provider.currentAccountId() == account && destination.value?.id == chat) { "Storage changed." }
        requirePeopleCooldown(account)
    }
    private suspend fun requirePeopleCooldown(account: Long) {
        val raw = dao.metadata("cooldown_$account")?.value
        check(raw != "unknown") { "Telegram requested a wait before further cloud analysis." }
        val deadline = BackupCooldown.deadline(raw)
        check(deadline == null || BackupCooldown.remainingMillis(deadline, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount()) == 0L) {
            "Telegram requested a wait before further cloud analysis."
        }
    }
    /** A background recognition worker can restore only the previously consented destination. */
    suspend fun preparePeopleDestination(account: Long, chat: Long) = operationGate.withPermit {
        check(provider.currentAccountId() == account && preferences.destination(account) == chat)
        requirePeopleCooldown(account)
        val verified = try { provider.verifyDestination(chat) }
        catch (error: CloudOperationException) {
            if (error.rateLimited) persistCooldown(account, error.retryAfterSeconds)
            throw error
        }
        check(provider.currentAccountId() == account && preferences.destination(account) == chat)
        if (destination.value == null) destination.value = verified
        check(destination.value?.id == chat)
    }
    suspend fun viewMedia(file: CloudFileEntity, progress: (Long) -> Unit, verifying: () -> Unit = {}, ready: suspend (File) -> Unit) =
        withContext(Dispatchers.IO) { cloudMedia.viewMedia(file, progress, verifying, ready) }
    /** External readers receive a descriptor only after the original passes full verification. */
    suspend fun pickerMedia(file: CloudFileEntity, ready: suspend (File) -> Unit) = withContext(Dispatchers.IO) {
        preparePeopleDestination(file.accountId, file.chatId)
        suspend fun checkSelected() {
            check(provider.currentAccountId() == file.accountId && preferences.destination(file.accountId) == file.chatId)
            val current = dao.file(file.key)
            check(current?.accountId == file.accountId && current.chatId == file.chatId &&
                current.messageId == file.messageId && current.sha256 == file.sha256 && current.size == file.size)
            check(dao.binnedMedia(file.accountId).none { it.chatId == file.chatId &&
                (it.cloudKey == file.key || it.mediaKey == file.key || it.mediaKey == "cloud:${file.key}") })
        }
        checkSelected()
        suspend fun handOver(verified: File) {
            currentCoroutineContext().ensureActive(); checkSelected(); ready(verified)
        }
        val cached = mediaCache.useIfPresent(file.model(), preferences.values.first().cacheMb * 1024L * 1024) {
            handOver(it); true
        } ?: false
        if (!cached) operationGate.withPermit {
            checkSelected()
            val retained = verifiedRetainedDownload(file, dao.file(file.key)?.localPath)
            // Open under the operation gate so Telegram-cache cleanup cannot race verification/open.
            // A seekable descriptor keeps the inode alive after the gate/lease ends, even if unlinked.
            val source = retained ?: try { provider.download(file.model()) {} }
            catch (error: CloudOperationException) {
                if (error.rateLimited) persistCooldown(file.accountId, error.retryAfterSeconds)
                throw error
            }
            check(VerifiedMediaCache.valid(source, file.model())) { "File verification failed." }
            handOver(source)
        }
    }
    suspend fun pickerThumbnail(file: CloudFileEntity): File? = withContext(Dispatchers.IO) {
        preparePeopleDestination(file.accountId, file.chatId)
        thumbnail(file, allowFullFallback = false).also {
            check(provider.currentAccountId() == file.accountId && preferences.destination(file.accountId) == file.chatId)
        }
    }
    /** Local bytes only: opening People must never start an original download. */
    suspend fun cachedPeopleMedia(file: CloudFileEntity, ready: suspend (File) -> Unit): Boolean = withContext(Dispatchers.IO) {
        check(provider.currentAccountId() == file.accountId && destination.value?.id == file.chatId)
        val retained = verifiedRetainedDownload(file, dao.file(file.key)?.localPath)
        if (retained != null) { ready(retained); true }
        else mediaCache.useIfPresent(file.model(), preferences.values.first().cacheMb * 1024L * 1024) { ready(it); true } ?: false
    }
    suspend fun recoverQueuedTransfers(account: Long) {
        dao.orphanCandidates(account).forEach { schedule(it.id) }
    }
    suspend fun reconcileBackup(account: Long, chat: Long) = operationGate.withPermit {
        check(provider.currentAccountId() == account)
        val pending = dao.backupPending(account, chat)
        pending.filter { it.state !in setOf("QUEUED", "FAILED") }.forEach {
            dao.state(it.id, TransferState.FAILED.name, "Interrupted. Checking the cloud before any retry.")
        }
        val ambiguous = pending.filter { it.pendingMessageId != null }
        val unresolved = mutableListOf<TransferEntity>()
        ambiguous.forEach { transfer ->
            val direct = resolvePendingUpload(transfer)
            if (direct != null) dao.confirm(direct, transfer.id, reconciliation = true)
            else unresolved += transfer
        }
        if (unresolved.isNotEmpty()) {
            // A full history scan handles TDLib replacing its temporary message ID after send.
            cloudIndex.rebuildLocked(chat)
            unresolved.forEach { transfer ->
                val found = dao.byMetadataId(account, chat, transfer.id)
                if (found != null) dao.confirm(found.model(), transfer.id, reconciliation = true)
                else dao.state(transfer.id, "FAILED", "Telegram may have accepted this upload, but it is not yet verifiable. Check the storage channel; confirm it is absent before retrying.")
            }
        }
        pending.filter { it.state !in setOf("QUEUED", "FAILED") && BackupPolicy.canSafelyRequeue(it.state, it.pendingMessageId) }.forEach {
            dao.state(it.id, "QUEUED")
        }
    }
    suspend fun restoreDestination(): Boolean = cloudDestination.restore()
    suspend fun selectDestination(id: Long) = cloudDestination.select(id)
    suspend fun createDestination(name: String = "") = cloudDestination.create(name)
    fun files(account: Long, chat: Long) = cloudCatalog.files(account, chat)
    fun storageStats(account: Long, chat: Long): Flow<CloudStorageStats> = cloudCatalog.storageStats(account, chat)
    fun folders(account: Long, chat: Long) = cloudCatalog.folders(account, chat)
    fun transfers(account: Long) = cloudCatalog.transfers(account)
    fun starredFiles(account: Long, chat: Long) = cloudCatalog.starred(account, chat)
    suspend fun starFile(file: CloudFileEntity, starred: Boolean) = cloudCatalog.star(file, starred)
    suspend fun finishPermanentDelete(account: Long, result: PermanentDeleteResult) = operationGate.withPermit {
        val deletingMediaKeys = result.mediaKeys.toSet()
        for (file in result.cloudFiles) {
            check(provider.currentAccountId() == file.accountId) { "Reconnect the Telegram account that owns the selected cloud items before deleting them." }
            if (dao.binnedMediaKeysForCloud(account, file.key).any { it !in deletingMediaKeys }) continue
            if (dao.albumMediaKeysForCloud(file.key).any { it !in deletingMediaKeys }) continue
            // The user may already have removed this message in Telegram. Treat a verified
            // missing reference as completed deletion so its stale Room row cannot return to Photos.
            val current = provider.resolve(file.model())
            if (current != null) provider.delete(file.model())
            dao.deleteFile(file.key)
        }
        // Remove the durable hide marker only after every requested cloud deletion succeeded.
        // If Telegram rejects one, the selected items remain in Bin and stay hidden from Photos.
        result.mediaKeys.chunked(400).forEach { keys ->
            dao.removeAlbumItemsByMediaKeys(keys)
            dao.deleteBinnedMedia(account, keys)
        }
    }
    suspend fun queueDownloads(files: List<CloudFileEntity>): Int {
        var queued = 0
        files.distinctBy { it.key }.forEach {
            if (!isLocallyAvailableAndValid(it)) {
                queueDownload(it)
                queued++
            }
        }
        return queued
    }
    fun galleryTransfers(account: Long, chat: Long, sourceUris: List<String>): Flow<List<GalleryTransferRecord>> =
        cloudCatalog.galleryTransfers(account, chat, sourceUris)
    suspend fun createFolder(parentId: String?, rawName: String) = cloudFolders.create(rawName, parentId)
    suspend fun renameFolder(folderId: String, rawName: String) = cloudFolders.rename(folderId, rawName)
    suspend fun moveFile(file: CloudFileEntity, folderId: String?) = cloudFolders.moveFile(file, folderId)
    suspend fun renameFile(file: CloudFileEntity, name: String) = cloudFolders.renameFile(file, name)
    internal suspend fun restoreLibraryFolder(account: Long, chat: Long, path: String) {
        cloudFolders.ensureFolderPath(account, chat, path)
    }
    internal suspend fun queueLibraryCopy(account: Long, chat: Long, encrypted: ByteArray,
        marker: (String) -> AppMetadataEntity?): String {
        preparePeopleDestination(account, chat)
        val id = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "upload_staging/$id")
        check(directory.mkdirs())
        val source = File(directory, "library.source")
        try {
            source.writeBytes(encrypted)
            dao.queueCopy(TransferEntity(id, account, chat, TransferDirection.UPLOAD.name,
                name = "TeleVault-${System.currentTimeMillis()}.tvault", sourceUri = "tvault-library:$id",
                mimeType = "application/vnd.televault.library", totalBytes = source.length()), marker(id))
        } catch (error: Exception) {
            source.delete()
            throw error
        }
        schedule(id)
        return id
    }
    suspend fun queueUpload(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose a private storage channel in Settings first." }
        provider.verifyDestination(chat.id)
        var queued = 0
        for (uri in uris.distinctBy(Uri::toString)) {
            require(uri.scheme == "content") { "Choose a file using Android's file picker." }
            if (dao.transferForSource(account, chat.id, uri.toString()) != null) continue
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            var name = "Selected file"
            var size = 0L
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) { name = cursor.getString(0) ?: name; if (!cursor.isNull(1)) size = cursor.getLong(1) }
            }
            require(size in 0..FileMetadata.MAX_FILE_SIZE) { "$name exceeds TeleVault's conservative 2 GB per-file limit." }
            name = safeName(name)
            val mime = context.contentResolver.getType(uri)?.takeIf { it.length <= 128 && it.contains('/') && it.none(Char::isISOControl) } ?: "application/octet-stream"
            val transfer = TransferEntity(UUID.randomUUID().toString(), account, chat.id, TransferDirection.UPLOAD.name,
            name = name, sourceUri = uri.toString(), mimeType = mime, totalBytes = size, originalCreatedAt = originalTimestamp(uri))
            dao.upsertTransfer(transfer)
            schedule(transfer.id)
            queued++
        }
        queued
    }
    suspend fun queueDownload(file: CloudFileEntity) {
        check(provider.currentAccountId() == file.accountId)
        val current = dao.file(file.key) ?: file
        if (isLocallyAvailableAndValid(current)) return
        val existing = dao.downloadForFile(file.accountId, file.chatId, file.key)
        if (existing != null) {
            if (existing.state !in setOf(TransferState.FAILED.name, TransferState.CANCELLED.name, TransferState.COMPLETED.name)) return
            if (existing.state == TransferState.FAILED.name) {
                retry(existing.id)
                return
            }
        }
        val transfer = TransferEntity(UUID.randomUUID().toString(), file.accountId, file.chatId, TransferDirection.DOWNLOAD.name,
        name = file.name, totalBytes = file.size, cloudKey = file.key)
        dao.upsertTransfer(transfer)
        schedule(transfer.id)
    }
    private suspend fun schedule(id: String) {
        val prefs = preferences.values.first()
        val constraints = Constraints.Builder().setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(prefs.chargingOnly).build()
        val candidate = dao.candidate(id)
        if (candidate != null) {
            val backup = preferences.backup.first()
            check(backup.enabled && !backup.paused && backup.account == candidate.accountId && backup.chat == candidate.chatId) { "Resume automatic backup for this account and destination before retrying." }
            val request = OneTimeWorkRequestBuilder<BackupWorker>().setInputData(workDataOf("account" to candidate.accountId, "chat" to candidate.chatId))
                .setConstraints(constraints).addTag(BackupRepository.TAG).build()
            transfers.enqueueUniqueWork("backup-now", ExistingWorkPolicy.KEEP, request)
            return
        }
        val request = OneTimeWorkRequestBuilder<TransferWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("televault-transfer").build()
        transfers.enqueueUniqueWork(id, ExistingWorkPolicy.KEEP, request)
    }
    suspend fun retry(id: String) {
        val transfer = requireNotNull(dao.transfer(id))
        check(transfer.accountId == provider.currentAccountId())
        check(transfer.state in setOf(TransferState.FAILED.name, TransferState.CANCELLED.name))
        if (dao.candidate(id) != null) {
            val backup = preferences.backup.first()
            check(backup.enabled && !backup.paused && backup.account == transfer.accountId && backup.chat == transfer.chatId) { "Resume automatic backup for this destination before retrying." }
        }
        // A send that outlived the process is recovered before another send is considered.
        if (transfer.direction == TransferDirection.UPLOAD.name && transfer.pendingMessageId != null) {
            resolvePendingUpload(transfer)?.let {
                dao.confirm(it, id, reconciliation = true)
                return
            }
            rebuildIndex(transfer.chatId)
            dao.byMetadataId(transfer.accountId, transfer.chatId, transfer.id)?.let {
                dao.confirm(it.model(), id, reconciliation = true)
                return
            }
            error("Telegram may have accepted this upload, but it is not yet verifiable. Check the storage channel; confirm it is absent before retrying.")
        }
        dao.upsertTransfer(transfer.copy(state = TransferState.QUEUED.name, error = null, transferredBytes = 0))
        schedule(id)
    }
    /** Re-sends an unresolved backup only after explicit user confirmation that it is absent in Telegram. */
    suspend fun retryAmbiguousBackupAfterConfirmedAbsence(id: String, expectedMessageId: Long) {
        val transfer = requireNotNull(dao.transfer(id))
        check(transfer.accountId == provider.currentAccountId())
        check(transfer.direction == TransferDirection.UPLOAD.name && transfer.state == TransferState.FAILED.name &&
        transfer.pendingMessageId == expectedMessageId && dao.candidate(id) != null) {
            "This item changed while you were reviewing it. Reopen Transfers and check its current status."
        }
        // Re-check both the durable message reference and the index immediately before consent is applied.
        reconcileBackup(transfer.accountId, transfer.chatId)
        val current = requireNotNull(dao.transfer(id))
        if (current.state == TransferState.COMPLETED.name) return
        check(current.state == TransferState.FAILED.name && current.pendingMessageId == expectedMessageId) {
            "This item changed while you were reviewing it. Reopen Transfers and check its current status."
        }
        check(dao.byMetadataId(current.accountId, current.chatId, current.id) == null) {
            "This upload is already in your library. Sync your library before retrying."
        }
        check(dao.requeueAmbiguousBackupAfterConfirmedAbsence(id, current.accountId, current.chatId, expectedMessageId) == 1) {
            "This item changed while you were reviewing it. Reopen Transfers and check its current status."
        }
        schedule(id)
    }
    private suspend fun resolvePendingUpload(transfer: TransferEntity): CloudFile? {
        val messageId = transfer.pendingMessageId ?: return null
        val file = provider.resolvePendingUpload(transfer.chatId, messageId) ?: return null
        check(file.accountId == transfer.accountId && file.chatId == transfer.chatId && file.id == transfer.id &&
        file.size == transfer.totalBytes && file.sha256 == transfer.sha256) {
            "A Telegram message exists at the interrupted upload reference, but its metadata does not match this file. Review it before retrying."
        }
        return file
    }
    suspend fun cancel(id: String) {
        val transfer = requireNotNull(dao.transfer(id))
        check(transfer.accountId == provider.currentAccountId())
        if (TransferState.valueOf(transfer.state) in TransferRules.terminal) return
        dao.state(id, TransferState.CANCELLED.name, if (transfer.direction == TransferDirection.UPLOAD.name && transfer.pendingMessageId != null)
            "Stopped locally. Telegram may already have accepted this upload. Sync your library to check its status." else null)
        transfers.cancelUniqueWork(id)
    }
    suspend fun logout() {
        preferences.backup(preferences.backup.first().copy(enabled = false, paused = true))
        transfers.cancelAllWorkByTag("televault-backup")
        val account = provider.currentAccountId()
        dao.activeTransfers(account).forEach { cancel(it.id) }
        provider.logout()
        destination.value = null
    }
    suspend fun executeTransfer(id: String, beforeUpload: suspend () -> Unit = {}, onUploadProgress: suspend (Long) -> Unit = {}, onUploadConfirmed: suspend (Long) -> Unit = {}): Boolean = operationGate.withPermit {
        withContext(Dispatchers.IO) {
            var transfer = requireNotNull(dao.transfer(id))
            if (transfer.state == TransferState.CANCELLED.name || transfer.state == TransferState.COMPLETED.name) return@withContext
            var downloadStage = "preparing the transfer"
            try {
                withTimeout(45_000) { provider.auth.first { it.step !in setOf(AuthStep.STARTING, AuthStep.CLOSING) && (it.step != AuthStep.READY || it.accountId != 0L) } }
                check(provider.currentAccountId() == transfer.accountId) { "Reconnect the account that queued this transfer." }
                check(transfer.state == TransferState.QUEUED.name) { "This transfer was interrupted. Sync your library before retrying." }
                state(id, TransferState.PREPARING)
                if (transfer.direction == TransferDirection.UPLOAD.name) {
                    check(preferences.destination(transfer.accountId) == transfer.chatId) { "The storage destination changed. This upload is suspended." }
                    val cooldownRaw = dao.metadata("cooldown_${transfer.accountId}")?.value
                    val cooldown = BackupCooldown.deadline(cooldownRaw)
                    if (cooldown != null) {
                        val nowWall = System.currentTimeMillis(); val nowElapsed = SystemClock.elapsedRealtime(); val boot = bootCount()
                        BackupCooldown.rebaseAfterReboot(cooldown, nowWall, nowElapsed, boot)?.let {
                            dao.metadata(AppMetadataEntity("cooldown_${transfer.accountId}", it))
                        }
                        check(BackupCooldown.remainingMillis(cooldown, nowWall, nowElapsed, boot) == 0L) {
                            "Telegram requested a wait. This upload will resume when the cooldown expires."
                        }
                    }
                    beforeUpload()
                    transfer = stage(transfer)
                    val duplicate = dao.duplicate(transfer.accountId, transfer.chatId, requireNotNull(transfer.sha256))
                    val verifiedDuplicate = FindVerifiedDuplicate(provider).run(transfer.accountId, transfer.chatId, requireNotNull(transfer.sha256), duplicate?.model())
                    if (verifiedDuplicate != null) { dao.confirm(verifiedDuplicate, id); clearUnknownCooldown(transfer.accountId); cleanupStage(transfer); return@withContext }
                    state(id, TransferState.UPLOADING)
                    val metadata = FileMetadata(transfer.id, transfer.name, transfer.mimeType, transfer.totalBytes,
                    transfer.originalCreatedAt, requireNotNull(transfer.sha256))
                    // Persist intent before invoking TDLib, including the response-loss window.
                    beforeUpload()
                    check(provider.currentAccountId() == transfer.accountId && preferences.destination(transfer.accountId) == transfer.chatId)
                    check(dao.pending(id, Long.MIN_VALUE) == 1) { "Transfer was cancelled before sending." }
                    val progressThrottle = TransferProgressThrottle()
                    val cloud = provider.upload(transfer.chatId, File(requireNotNull(transfer.stagedPath)), metadata,
                    onProgress = { uploaded ->
                        val bytes = uploaded.coerceIn(0, transfer.totalBytes)
                        if (progressThrottle.shouldPersist(bytes, transfer.totalBytes, SystemClock.elapsedRealtime())) {
                            dao.progress(id, bytes, transfer.totalBytes)
                            onUploadProgress(bytes)
                        }
                    },
                    onPending = { messageId -> check(dao.pending(id, messageId) == 1) { "Transfer was cancelled after sending. Sync your library to reconcile." } })
                    ensureNotCancelled(id)
                    state(id, TransferState.VERIFYING)
                    dao.confirm(cloud, id)
                    clearUnknownCooldown(transfer.accountId)
                    onUploadConfirmed(transfer.totalBytes)
                    cleanupStage(transfer)
                } else {
                    downloadStage = "locating the cloud file"
                    val file = requireNotNull(dao.file(requireNotNull(transfer.cloudKey))) { "Sync your library to locate this file." }
                    state(id, TransferState.DOWNLOADING)
                    val budget = preferences.values.first().cacheMb * 1024L * 1024
                    downloadStage = "checking for an existing local copy"
                    if (isLocallyAvailableAndValid(file)) {
                        state(id, TransferState.COMPLETED)
                        clearUnknownCooldown(transfer.accountId)
                        return@withContext
                    }
                    var verifiedSource = verifiedRetainedDownload(file, dao.file(file.key)?.localPath)
                    if (verifiedSource == null && file.size <= budget) {
                        val savedFromCache = mediaCache.useIfPresent(file.model(), budget) { cached ->
                            downloadStage = "saving the cached copy to Gallery"
                            state(id, TransferState.VERIFYING)
                            ensureNotCancelled(id)
                            saveMediaToDeviceStorage(file, cached).also { dao.localPath(file.key, it) }
                        }
                        if (savedFromCache != null) {
                            state(id, TransferState.COMPLETED)
                            clearUnknownCooldown(transfer.accountId)
                            return@withContext
                        }
                    }
                    if (verifiedSource == null) {
                        downloadStage = "downloading the file from Telegram"
                        val progressThrottle = TransferProgressThrottle()
                        val downloaded = provider.download(file.model()) { downloadedBytes ->
                            val bytes = downloadedBytes.coerceIn(0, file.size)
                            if (progressThrottle.shouldPersist(bytes, file.size, SystemClock.elapsedRealtime()))
                                dao.progress(id, bytes, file.size)
                        }
                        downloadStage = "verifying the downloaded file"
                        state(id, TransferState.VERIFYING)
                        require(downloaded.length() == file.size && hash(downloaded) == file.sha256) { "Download verification failed: size or SHA-256 does not match. This file has not been marked complete." }
                        ensureNotCancelled(id)
                        verifiedSource = downloaded
                    } else {
                        downloadStage = "verifying the retained local copy"
                        state(id, TransferState.VERIFYING)
                    }
                    ensureNotCancelled(id)
                    val verified = requireNotNull(verifiedSource)
                    require(verified.length() == file.size && hash(verified) == file.sha256) { "The download source failed verification." }
                    downloadStage = "saving the verified copy to Gallery"
                    val savedUri = saveMediaToDeviceStorage(file, verified)
                    dao.localPath(file.key, savedUri)
                    state(id, TransferState.COMPLETED)
                    clearUnknownCooldown(transfer.accountId)
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    val current = dao.transfer(id)
                    if (current != null && current.state !in TransferRules.terminal.map { it.name })
                        dao.state(id, TransferState.FAILED.name, "Transfer interrupted. Sync your library before retrying; Telegram may have accepted an upload.")
                }
                throw cancelled
            } catch (exception: Exception) {
                val retryAfter = (exception as? CloudOperationException)?.retryAfterSeconds
                if ((exception as? CloudOperationException)?.rateLimited == true) {
                    val value = retryAfter?.let { BackupCooldown.extend(
                        dao.metadata("cooldown_${transfer.accountId}")?.value, it, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount()) } ?: "unknown"
                    dao.metadata(AppMetadataEntity("cooldown_${transfer.accountId}", value))
                } else clearUnknownCooldown(transfer.accountId)
                if (dao.candidate(id) != null && dao.transfer(id)?.pendingMessageId == null &&
                    (exception is java.io.IOException || (exception as? CloudOperationException)?.transient == true)) {
                    val attempts = (dao.metadata("attempts_$id")?.value?.toIntOrNull() ?: 0) + 1
                    dao.metadata(AppMetadataEntity("attempts_$id", attempts.toString()))
                    if (attempts <= 3) dao.metadata(AppMetadataEntity("retry_$id", (System.currentTimeMillis() + maxOf(retryAfter ?: 0, 30L * (1L shl attempts)) * 1000).toString()))
                }
                if (dao.transfer(id)?.state != TransferState.CANCELLED.name)
                    dao.state(id, TransferState.FAILED.name, friendlyError(
                        if (transfer.direction == TransferDirection.DOWNLOAD.name && exception is java.io.IOException)
                            DownloadIoStageException(downloadStage, exception)
                        else exception,
                    ))
            }
        }
        dao.transfer(id)?.state == TransferState.COMPLETED.name
    }
    private fun bootCount(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)
    private suspend fun clearUnknownCooldown(account: Long) {
        if (dao.metadata("cooldown_$account")?.value == "unknown") dao.deleteMetadata("cooldown_$account")
    }
    private suspend fun state(id: String, next: TransferState) {
        val current = requireNotNull(dao.transfer(id))
        TransferRules.requireTransition(TransferState.valueOf(current.state), next)
        check(dao.transition(id, current.state, next.name) == 1) { "Transfer state changed. It may have been cancelled." }
    }
    private fun originalTimestamp(uri: Uri): Long {
        val fallback = System.currentTimeMillis()
        return runCatching {
            val isMedia = uri.authority == MediaStore.AUTHORITY
            val column = if (isMedia) MediaStore.Images.ImageColumns.DATE_TAKEN else DocumentsContract.Document.COLUMN_LAST_MODIFIED
            context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it in 1..(fallback + 86_400_000) } else null
            } ?: fallback
        }.getOrDefault(fallback)
    }
    private suspend fun ensureNotCancelled(id: String) {
        currentCoroutineContext().ensureActive()
        check(dao.transfer(id)?.state != TransferState.CANCELLED.name) { "Transfer was cancelled." }
    }
    private suspend fun stage(original: TransferEntity): TransferEntity {
        val directory = File(context.noBackupFilesDir, "upload_staging/${original.id}").apply { mkdirs() }
        val file = File(directory, original.name)
        var total = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val stream = if (original.sourceUri == "tvault-library:${original.id}") {
                File(directory, "library.source").inputStream()
            } else context.contentResolver.openInputStream(original.sourceUri.toUri())
            stream.use { input ->
                requireNotNull(input) { "Cannot read this file. Choose it again in the file picker." }
                file.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= FileMetadata.MAX_FILE_SIZE) { "This file exceeds the 2 GB per-file limit." }
                        require(StatFs(directory.path).availableBytes > count + 32 * 1024 * 1024) { "Not enough free space to prepare this file safely." }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(total > 0) { "Empty files cannot be uploaded in this version." }
            return original.copy(state = TransferState.PREPARING.name, totalBytes = total, stagedPath = file.path,
            sha256 = digest.digest().joinToString("") { "%02x".format(it) }).also {
                check(dao.staged(it.id, it.totalBytes, file.path, requireNotNull(it.sha256)) == 1) { "Transfer was cancelled during preparation." }
            }
        } catch (error: Exception) { file.delete(); throw error }
    }
    private fun cleanupStage(transfer: TransferEntity) {
        val root = File(context.noBackupFilesDir, "upload_staging").canonicalFile
        val directory = File(root, transfer.id).canonicalFile
        if (directory.parentFile == root) directory.deleteRecursively()
    }
    suspend fun cleanupCompletedUploadStages(accountId: Long): Long = withContext(Dispatchers.IO) {
        require(accountId != 0L)
        val root = File(context.noBackupFilesDir, "upload_staging").canonicalFile
        if (!root.isDirectory) return@withContext 0L
        val completedIds = dao.completedUploadIds(accountId).toHashSet()
        var released = 0L
        root.listFiles()?.forEach { directory ->
            if (!directory.isDirectory || directory.name !in completedIds || directory.canonicalFile.parentFile != root) return@forEach
            val files = directory.walkTopDown().filter { it.isFile }
            val bytes = files.sumOf { it.length() }
            if (directory.deleteRecursively()) released += bytes
        }
        released
    }
    suspend fun cleanupCompletedUploadStages(): Long = withContext(Dispatchers.IO) {
        val root = File(context.noBackupFilesDir, "upload_staging").canonicalFile
        if (!root.isDirectory) return@withContext 0L
        var released = 0L
        root.listFiles()?.forEach { directory ->
            if (!directory.isDirectory || directory.canonicalFile.parentFile != root) return@forEach
            val transfer = dao.transfer(directory.name) ?: return@forEach
            if (!UploadStagingCleanupPolicy.canDelete(transfer.direction, transfer.state)) return@forEach
            val bytes = directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            if (directory.deleteRecursively()) released += bytes
        }
        released
    }
    private suspend fun retainVerifiedDownload(file: CloudFileEntity, source: File): File = withContext(Dispatchers.IO) {
        val target = retainedDownload(file)
        val directory = requireNotNull(target.parentFile).apply { check(isDirectory || mkdirs()) }
        if (target.isFile && target.length() == file.size && hash(target) == file.sha256) return@withContext target
        val temporary = File(directory, "${target.name}.partial")
        try {
            source.inputStream().use { input ->
                java.io.FileOutputStream(temporary).use { output ->
                    input.copyTo(output, 256 * 1024)
                    output.fd.sync()
                }
            }
            check(temporary.length() == file.size && hash(temporary) == file.sha256) { "The retained download failed verification." }
            check(temporary.renameTo(target)) { "Could not save the verified download in TeleVault storage." }
            target
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }
    private fun retainedDownload(file: CloudFileEntity): File = File(context.filesDir,
        "downloads/${file.accountId}_${file.chatId}_${file.messageId}/${safeName(file.name)}")
    private suspend fun verifiedRetainedDownload(file: CloudFileEntity, path: String?): File? {
        val candidate = path?.takeIf { !it.startsWith("content://") }?.let(::File)
        if (candidate != null && candidate.canonicalFile == retainedDownload(file).canonicalFile && VerifiedMediaCache.valid(candidate, file.model())) {
            return candidate
        }
        val target = retainedDownload(file)
        if (target.isFile && VerifiedMediaCache.valid(target, file.model())) {
            return target
        }
        return null
    }
    fun safeMediaFileName(rawName: String, mimeType: String): String {
        val baseClean = safeName(rawName)
        val ext = when {
            mimeType.equals("image/jpeg", ignoreCase = true) || mimeType.equals("image/jpg", ignoreCase = true) -> "jpg"
            mimeType.equals("image/png", ignoreCase = true) -> "png"
            mimeType.equals("image/webp", ignoreCase = true) -> "webp"
            mimeType.equals("image/gif", ignoreCase = true) -> "gif"
            mimeType.equals("image/heic", ignoreCase = true) -> "heic"
            mimeType.equals("video/mp4", ignoreCase = true) -> "mp4"
            mimeType.equals("video/3gpp", ignoreCase = true) -> "3gp"
            mimeType.equals("video/webm", ignoreCase = true) -> "webm"
            mimeType.equals("video/x-matroska", ignoreCase = true) -> "mkv"
            else -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        }
        val hasExt = baseClean.contains(".") && baseClean.substringAfterLast(".").isNotBlank()
        return if (!hasExt && !ext.isNullOrBlank()) "$baseClean.$ext" else baseClean
    }
    suspend fun isLocallyAvailableAndValid(file: CloudFileEntity): Boolean = withContext(Dispatchers.IO) {
        // Local availability is a recovery claim. Size alone cannot prove a durable cloud
        // download is intact, so historical records without a verified digest are not reused.
        if (file.sha256.isNullOrBlank()) return@withContext false
        val path = dao.file(file.key)?.localPath ?: file.localPath
        if (!path.isNullOrBlank()) {
            if (path.startsWith("content://")) {
                val uri = path.toUri()
                val isValid = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buf = ByteArray(256 * 1024)
                        var bytes = 0L
                        while (true) {
                            val count = stream.read(buf)
                            if (count < 0) break
                            digest.update(buf, 0, count)
                            bytes += count
                        }
                        val hashMatches = digest.digest().joinToString("") { "%02x".format(it) }.equals(file.sha256, ignoreCase = true)
                        bytes == file.size && hashMatches
                    } ?: false
                }.getOrDefault(false)
                if (isValid) return@withContext true
            } else {
                val candidate = if (path.startsWith("file://")) File(Uri.parse(path).path ?: path) else File(path)
                if (verifiedFileMatches(candidate, file.size, file.sha256)) {
                    return@withContext true
                }
            }
        }
        if (file.mimeType.startsWith("image/") || file.mimeType.startsWith("video/")) {
            val match = runCatching {
                media.findLocalContentMatch(file, GalleryReconciliationBudget(100L * 1024 * 1024))
            }.getOrNull()
            if (match != null) {
                dao.localPath(file.key, match.uri)
                return@withContext true
            }
        }
        false
    }
    suspend fun saveMediaToDeviceStorage(file: CloudFileEntity, source: File): String = withContext(Dispatchers.IO) {
        var stage = "preparing the device copy"
        try {
            require(!file.sha256.isNullOrBlank()) { "This file has no trustworthy SHA-256 metadata and cannot be saved as a verified device copy." }
            val name = safeMediaFileName(file.name, file.mimeType)
            val isVideo = file.mimeType.startsWith("video/")
            val isImage = file.mimeType.startsWith("image/")
            val storageDir = context.getExternalFilesDir(null) ?: context.filesDir
            val availableBytes = runCatching { StatFs(storageDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
            require(availableBytes > file.size + 16 * 1024 * 1024) {
            "Insufficient device storage to save ${file.name}. Free up space and try again."
            }
            val savedUri: Uri = if (android.os.Build.VERSION.SDK_INT >= 29) {
                val collectionUri = when {
                    isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    isImage -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }
                val relativePath = when {
                    isVideo -> android.os.Environment.DIRECTORY_MOVIES + "/TeleVault"
                    isImage -> android.os.Environment.DIRECTORY_PICTURES + "/TeleVault"
                    else -> android.os.Environment.DIRECTORY_DOWNLOADS + "/TeleVault"
                }
                val values = android.content.ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, file.mimeType.ifBlank { if (isVideo) "video/mp4" else "image/jpeg" })
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                stage = "creating its Gallery entry"
                val uri = context.contentResolver.insert(collectionUri, values)
                ?: throw java.io.IOException("Could not create storage entry for $name in $collectionUri")
                try {
                    stage = "writing the image or video to Gallery"
                    context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                        source.inputStream().use { input ->
                            input.copyTo(out, 256 * 1024)
                        }
                    } ?: throw java.io.IOException("Could not write to MediaStore at $uri")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    stage = "publishing the image or video in Gallery"
                    context.contentResolver.update(uri, values, null, null)
                    val published = context.contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null,
                )?.use { cursor -> cursor.moveToFirst() && cursor.getInt(0) == 0 } == true
                    if (!published) {
                        throw java.io.IOException("Android has not published the saved item yet.")
                    }
                    uri
                } catch (error: Exception) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                    throw error
                }
            } else {
                // Before scoped storage, use the app-private durable download directory rather
                // than requesting broad public-storage write permission. Users can export through SAF.
                stage = "creating its private device copy"
                val targetFile = retainedDownload(file)
                targetFile.parentFile?.let { parent ->
                    if (!parent.exists() && !parent.mkdirs()) throw java.io.IOException("Could not create private download directory.")
                }
                if (source.canonicalFile == targetFile.canonicalFile) {
                    return@withContext targetFile.absolutePath
                }
                val tempFile = File(targetFile.parentFile, "${targetFile.name}.partial_${System.currentTimeMillis()}")
                try {
                    stage = "writing its private device copy"
                    source.inputStream().use { input ->
                        java.io.FileOutputStream(tempFile).use { out ->
                            input.copyTo(out, 256 * 1024)
                            out.fd.sync()
                        }
                    }
                    if (!tempFile.renameTo(targetFile)) {
                        throw java.io.IOException("Could not finish the private device copy.")
                    }
                    Uri.fromFile(targetFile)
                } catch (error: Exception) {
                    tempFile.delete()
                    throw error
                }
            }
            // Verify the saved file's size and SHA-256 before reporting the download as complete.
            // Keep the provider-returned URI here: volume-specific MediaStore URIs can behave
            // differently from their aggregate external URI on some Android versions.
            stage = "verifying the saved device copy"
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var bytesRead = 0L
                val buffer = ByteArray(256 * 1024)
                val stream = if (savedUri.scheme == "content") {
                    context.contentResolver.openInputStream(savedUri)
                } else {
                    File(savedUri.path!!).inputStream()
                } ?: throw java.io.IOException("Could not open the saved device copy for verification.")
                stream.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        bytesRead += read
                    }
                }
                val computedHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (bytesRead != file.size || !computedHash.equals(file.sha256, ignoreCase = true)) {
                    throw java.io.IOException("Verification of the saved device copy failed.")
                }
            } catch (error: Exception) {
                if (savedUri.scheme == "content") {
                    runCatching { context.contentResolver.delete(savedUri, null, null) }
                } else {
                    File(savedUri.path!!).delete()
                }
                throw error
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                // The item is now verified and published, so return the aggregate URI used by
                // MediaStore scans and gallery reconciliation.
                val collection = when {
                    isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
                }
                android.content.ContentUris.withAppendedId(collection, android.content.ContentUris.parseId(savedUri)).toString()
            } else requireNotNull(savedUri.path)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: Exception) {
            throw DeviceDownloadSaveException(stage, error)
        }
    }
    suspend fun rebuildIndex(chatId: Long = requireNotNull(destination.value).id) = cloudIndex.rebuild(chatId)
    suspend fun delete(file: CloudFileEntity) {
        check(destination.value?.id == file.chatId) { "Choose the storage that owns this file before deleting it." }
        cloudCatalog.delete(file)
    }
    suspend fun export(file: CloudFileEntity, uri: Uri) = withContext(Dispatchers.IO) {
        check(provider.currentAccountId() == file.accountId)
        val path = dao.file(file.key)?.localPath ?: retainedDownload(file).takeIf { it.isFile }?.path
        requireNotNull(path) { "Download and verify this file before saving a copy." }
        require(uri.scheme == "content")
        context.contentResolver.openOutputStream(uri, "w").use { out ->
            requireNotNull(out) { "Cannot write to the selected destination." }
            if (path.startsWith("content://")) {
                context.contentResolver.openInputStream(path.toUri())?.use { it.copyTo(out) }
            } else {
                val local = File(path)
                check(local.isFile && local.length() == file.size && hash(local) == file.sha256) { "The cached copy is unavailable or changed. Download it again." }
                local.inputStream().use { it.copyTo(out) }
            }
        }
    }
    suspend fun prepareShareUri(file: CloudFileEntity): Uri = withContext(Dispatchers.IO) {
        val root = File(context.cacheDir, "shared_files").apply { check(isDirectory || mkdirs()) { "Could not prepare a verified file for sharing." } }
        val expireBefore = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
        root.listFiles()?.filter { it.isFile && it.lastModified() < expireBefore }?.forEach(File::delete)
        val target = File(root, "${file.accountId}_${file.chatId}_${file.messageId}_${UUID.randomUUID()}_${safeMediaFileName(file.name, file.mimeType)}")
        val temporary = File(root, ".${UUID.randomUUID()}.partial")
        try {
            cloudMedia.viewMedia(file, progress = {}, verifying = {}) { verified ->
                verified.inputStream().use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
                }
                check(temporary.isFile && temporary.length() == file.size && hash(temporary) == file.sha256) {
                    "The file could not be verified for sharing."
                }
                check(temporary.renameTo(target)) { "Could not prepare the verified file for sharing." }
            }
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", target)
        } catch (error: Exception) {
            temporary.delete()
            target.delete()
            throw error
        }
    }
    suspend fun open(file: CloudFileEntity) = withContext(Dispatchers.IO) {
        check(provider.currentAccountId() == file.accountId) { "Reconnect the account that owns this file." }
        val localPath = dao.file(file.key)?.localPath
        val uri = if (localPath?.startsWith("content://") == true) {
            localPath.toUri()
        } else {
            val local = localPath?.let(::File) ?: retainedDownload(file).takeIf { it.isFile }
            check(local != null && local.isFile && local.length() == file.size && hash(local) == file.sha256) {
                "Download and verify this file before opening it."
            }
            val retained = retainVerifiedDownload(file, local)
            dao.localPath(file.key, retained.path)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", retained)
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, file.mimeType.ifBlank { "application/octet-stream" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { context.startActivity(Intent.createChooser(intent, "Open ${safeName(file.name)}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: android.content.ActivityNotFoundException) { error("No installed app can open this file. Save a verified copy to choose another app.") }
    }
    suspend fun cacheBytes(): Long = cloudMedia.cacheBytes()
    suspend fun trimTelegramMediaCache(accountId: Long, chatId: Long) = withContext(Dispatchers.IO) {
        if (!TelegramCacheCleanupPolicy.needsCleanup(context.cacheDir.usableSpace)) return@withContext
        operationGate.withPermit {
            if (provider.currentAccountId() == accountId && destination.value?.id == chatId &&
                preferences.destination(accountId) == chatId && TelegramCacheCleanupPolicy.needsCleanup(context.cacheDir.usableSpace)) {
                provider.optimizeLocalFileCache(
                    chatId, TelegramCacheCleanupPolicy.TARGET_BYTES,
                    TelegramCacheCleanupPolicy.TTL_SECONDS, TelegramCacheCleanupPolicy.IMMUNITY_SECONDS,
                )
            }
        }
    }

    suspend fun releaseTelegramMediaCache(): Long = operationGate.withPermit {
        val accountId = provider.currentAccountId()
        val chatId = destination.value?.id ?: error("Select your private storage destination first.")
        check(preferences.destination(accountId) == chatId) { "Reconnect and select your private storage destination first." }
        provider.optimizeLocalFileCache(
            chatId,
            maxBytes = 0L,
            ttlSeconds = TelegramCacheCleanupPolicy.TTL_SECONDS,
            immunityDelaySeconds = TelegramCacheCleanupPolicy.IMMUNITY_SECONDS,
        )
    }

    /** Read-only button availability, without hashing originals or issuing Telegram requests. */
    suspend fun canOfferFreeUpSpace(photo: DevicePhoto, expected: CloudFileEntity): Boolean = withContext(Dispatchers.IO) {
        val account = provider.currentAccountId()
        if (account != expected.accountId || destination.value?.id != expected.chatId ||
            preferences.destination(account) != expected.chatId) return@withContext false
        val current = dao.file(expected.key) ?: return@withContext false
        if (FreeUpSpacePolicy.refreshedReference(expected, current.model()) == null) return@withContext false
        val hash = current.sha256?.lowercase() ?: return@withContext false
        val upload = dao.completedUploadForFreeUpSpace(account, current.chatId, photo.uri, current.key, hash, photo.size)
            ?: dao.completedUploadEvidenceForCloudFile(account, current.chatId, current.key, hash, photo.size)
        val backup = dao.backupRecord(account, current.chatId, hash)
        FreeUpSpacePolicy.canOffer(photo, current, account, current.chatId, upload, backup?.cloudKey,
            dao.hasUnresolvedUpload(account, current.chatId, photo.uri)) &&
            provider.currentAccountId() == account && destination.value?.id == current.chatId
    }

    /** Rechecks the completed source upload evidence and current Telegram message identity. */
    suspend fun diagnoseFreeUpSpace(photo: DevicePhoto, localSha256: String, expected: CloudFileEntity): FreeUpSpacePolicy.SkipReason? =
        operationGate.withPermit {
            val account = provider.currentAccountId()
            if (account != expected.accountId || preferences.destination(account) != expected.chatId ||
                destination.value?.id != expected.chatId) return@withPermit FreeUpSpacePolicy.SkipReason.ACCOUNT_DESTINATION_MISMATCH
            if (dao.hasUnresolvedUpload(account, expected.chatId, photo.uri)) return@withPermit FreeUpSpacePolicy.SkipReason.UNRESOLVED_UPLOAD
            val current = dao.file(expected.key) ?: return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_RECORD_MISSING
            if (current.accountId != account || current.chatId != expected.chatId || current.messageId != expected.messageId ||
                current.size != photo.size || current.mimeType != photo.mimeType || !current.sha256.equals(localSha256, true))
                return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_METADATA_MISMATCH
            val upload = dao.completedUploadForFreeUpSpace(account, expected.chatId, photo.uri, expected.key,
                localSha256.lowercase(), photo.size)
                ?: dao.completedUploadEvidenceForCloudFile(account, expected.chatId, expected.key, localSha256.lowercase(), photo.size)
                ?: return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_METADATA_MISMATCH
            // Android assigns a new MediaStore URI to a downloaded copy. In that case, the fresh
            // SHA-256 plus the exact completed upload/cloud-message evidence identifies the bytes;
            // the old URI's candidate snapshot cannot describe this restored row.
            if (!FreeUpSpacePolicy.uploadSourceVersionMatches(photo, upload.transfer.sourceUri, upload.candidateSize,
                    upload.candidateModifiedAt, upload.candidateGeneration))
                return@withPermit FreeUpSpacePolicy.SkipReason.LOCAL_CHANGED
            val backup = dao.backupRecord(account, expected.chatId, localSha256.lowercase())
                ?.takeIf { it.cloudKey == expected.key }
                ?: return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_METADATA_MISMATCH
            val live = provider.resolve(current.model()) ?: return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_MESSAGE_UNAVAILABLE
            val refreshed = FreeUpSpacePolicy.refreshedReference(current, live)
                ?: return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_METADATA_MISMATCH
            if (refreshed.telegramFileId != current.telegramFileId) dao.upsertFiles(listOf(refreshed))
            if (!FreeUpSpacePolicy.exactLiveEvidence(refreshed, live, localSha256, upload.transfer.totalBytes, upload.transfer.sha256,
                    dao.hasUnresolvedUpload(account, expected.chatId, photo.uri)) || backup.cloudKey != refreshed.key)
                return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_METADATA_MISMATCH
            if (provider.currentAccountId() != account || preferences.destination(account) != expected.chatId ||
                dao.hasUnresolvedUpload(account, expected.chatId, photo.uri)) return@withPermit FreeUpSpacePolicy.SkipReason.ACCOUNT_DESTINATION_MISMATCH
            null
        }
    suspend fun verifyFreeUpSpace(photo: DevicePhoto, localSha256: String, expected: CloudFileEntity): Boolean =
        diagnoseFreeUpSpace(photo, localSha256, expected) == null
    suspend fun trimCache() = cloudMedia.trimCache(preferences.values.first().cacheMb * 1024L * 1024)
    suspend fun clearCache() = withContext(Dispatchers.IO) {
        SingletonImageLoader.get(context).memoryCache?.clear()
        SingletonImageLoader.get(context).diskCache?.clear()
        cloudMedia.clearCache()
    }
    companion object {
        fun safeName(value: String): String = value.replace(Regex("[\\p{Cntrl}/\\\\]"), "_").trim().take(160).takeUnless { it.isBlank() || it in setOf(".", "..") } ?: "file"
        suspend fun hash(file: File): String = withContext(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) { currentCoroutineContext().ensureActive(); val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        internal suspend fun verifiedFileMatches(file: File, expectedSize: Long, expectedSha256: String?): Boolean =
            withContext(Dispatchers.IO) {
                if (expectedSize < 0 || expectedSha256.isNullOrBlank() || !file.isFile || file.length() != expectedSize) return@withContext false
                try {
                    hash(file).equals(expectedSha256, ignoreCase = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
        fun friendlyError(error: Throwable): String = when (error) {
            is DeviceDownloadSaveException -> error.message ?: "The device copy could not be saved."
            is DownloadIoStageException -> error.message ?: "The download failed during file I/O."
            is SecurityException -> "Access to this file expired. Select it again in Android's file picker."
            is java.io.IOException -> "A file could not be read or written. Check free space and try again."
            is TimeoutCancellationException -> "The operation timed out. Check your connection and sync your library before retrying an upload."
            else -> error.message?.take(280) ?: "The operation could not be completed. Please retry."
        }
}}
