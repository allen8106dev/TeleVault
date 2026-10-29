package com.allen.televault.data.repository

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VaultRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val provider: CloudStorageProvider,
    private val dao: VaultDao,
    private val preferences: VaultPreferences,
    private val media: DeviceMediaRepository,
) {
    val destination = MutableStateFlow<Destination?>(null)
    private val operationGate = BoundedOperationGate(maxConcurrent = 1)
    private val destinationMutex = Mutex()
    private val transfers get() = WorkManager.getInstance(context)
    private val mediaCache = VerifiedMediaCache(File(context.cacheDir, "verified_media"))
    private val thumbnailCache = CloudThumbnailCache(File(context.cacheDir, "cloud_thumbnails"))
    private val thumbnailRequests = Semaphore(2)
    private val thumbnailFallbackBudget = ThumbnailFallbackBudget()

    suspend fun thumbnail(file: CloudFileEntity, allowFullFallback: Boolean): File? = thumbnailRequests.withPermit {
        check(provider.currentAccountId() == file.accountId) { "Reconnect the account that owns this media." }
        val current = dao.file(file.key) ?: file
        try { loadThumbnail(current, allowFullFallback) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!error.isStaleCloudReference()) throw error
            // The message reference is durable. Refresh that one message, then update this
            // account/destination/message row in place; backup history and message identity stay.
            val entity = refreshCloudRecord(current) ?: throw error
            loadThumbnail(entity, allowFullFallback)
        }
    }

    private suspend fun refreshCloudRecord(current: CloudFileEntity): CloudFileEntity? {
        val refreshed = try { provider.resolve(current.model()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null } ?: return null
        if (refreshed.accountId != current.accountId || refreshed.chatId != current.chatId || refreshed.messageId != current.messageId)
            return null
        val entity = CloudFileEntity.from(refreshed).copy(
            localPath = current.localPath.takeIf { current.sha256 == refreshed.sha256 },
            indexGeneration = current.indexGeneration,
            folderId = current.folderId.takeIf { current.folder == refreshed.folder },
        )
        dao.upsertFiles(listOf(entity))
        return entity
    }

    private suspend fun loadThumbnail(file: CloudFileEntity, allowFullFallback: Boolean): File? = thumbnailCache.get(
        file.model(), fetch = {
            if (!networkAvailable()) null else try {
                CloudRetry.run { provider.downloadThumbnail(file.model()) }
            } catch (error: CloudOperationException) {
                if (error.rateLimited) persistCooldown(file.accountId, error.retryAfterSeconds)
                throw error
            }
        }, fallback = {
            if (!file.mimeType.startsWith("image/")) return@get null
            val original = dao.file(file.key)?.localPath?.let(::File) ?: return@get null
            if (VerifiedMediaCache.valid(original, file.model())) original
            else if (!allowFullFallback || !networkAvailable() || !thumbnailFallbackBudget.reserve(file.size)) null
            else try {
                CloudRetry.run { provider.download(file.model()) { } }
                    .takeIf { VerifiedMediaCache.valid(it, file.model()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: CloudOperationException) {
                if (error.rateLimited) persistCooldown(file.accountId, error.retryAfterSeconds)
                throw error
            }
        })

    private suspend fun persistCooldown(account: Long, retryAfterSeconds: Long?) {
        val key = "cooldown_$account"
        val value = retryAfterSeconds?.let { BackupCooldown.extend(dao.metadata(key)?.value, it,
            System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount()) } ?: "unknown"
        dao.metadata(AppMetadataEntity(key, value))
    }

    private fun Exception.isStaleCloudReference(): Boolean =
        message?.contains("metadata", ignoreCase = true) == true ||
            message?.contains("stored document", ignoreCase = true) == true

    private fun networkAvailable(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    suspend fun viewMedia(file: CloudFileEntity, progress: (Long) -> Unit, verifying: () -> Unit = {}, ready: suspend (File) -> Unit) {
        check(provider.currentAccountId() == file.accountId)
        val current = dao.file(file.key) ?: file
        try { viewMediaCurrent(current, progress, verifying, ready) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: CloudOperationException) {
            if (error.rateLimited) persistCooldown(file.accountId, error.retryAfterSeconds)
            if (!error.isStaleCloudReference()) throw error
            val refreshed = refreshCloudRecord(current) ?: throw error
            if (refreshed.id != current.id || refreshed.sha256 != current.sha256 || refreshed.size != current.size)
                throw IllegalStateException("Telegram metadata changed. The cloud index was refreshed; reopen this item to load its current version.")
            viewMediaCurrent(refreshed, progress, verifying, ready)
        }
        catch (error: Exception) {
            if (!error.isStaleCloudReference()) throw error
            val refreshed = refreshCloudRecord(current) ?: throw error
            if (refreshed.id != current.id || refreshed.sha256 != current.sha256 || refreshed.size != current.size)
                throw IllegalStateException("Telegram metadata changed. The cloud index was refreshed; reopen this item to load its current version.")
            viewMediaCurrent(refreshed, progress, verifying, ready)
        }
    }

    private suspend fun viewMediaCurrent(file: CloudFileEntity, progress: (Long) -> Unit, verifying: () -> Unit, ready: suspend (File) -> Unit) {
        val retained = verifiedRetainedDownload(file, dao.file(file.key)?.localPath)
        if (retained != null) {
            check(provider.currentAccountId() == file.accountId)
            ready(retained)
            return
        }
        // If the file was already saved to device storage as a content URI, serve it from there
        // via the verified media cache instead of re-downloading from Telegram.
        val savedLocalPath = dao.file(file.key)?.localPath
        if (savedLocalPath?.startsWith("content://") == true) {
            val budget = preferences.values.first().cacheMb * 1024L * 1024
            mediaCache.use(file.model(), budget, fetch = {
                operationGate.withPermit {
                    check(provider.currentAccountId() == file.accountId)
                    val tempFile = File(context.cacheDir, "tvview_${file.accountId}_${file.messageId}.tmp")
                    verifying()
                    val copied = runCatching {
                        context.contentResolver.openInputStream(savedLocalPath.toUri())?.use { input ->
                            tempFile.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
                        }
                        VerifiedMediaCache.valid(tempFile, file.model())
                    }.getOrDefault(false)
                    if (copied) tempFile
                    else {
                        tempFile.delete()
                        provider.download(file.model()) { progress(it) }.also { verifying() }
                    }
                }
            }) { cached ->
                check(provider.currentAccountId() == file.accountId)
                ready(cached)
            }
            return
        }
        val budget = preferences.values.first().cacheMb * 1024L * 1024
        mediaCache.use(file.model(), budget, fetch = {
            operationGate.withPermit {
                check(provider.currentAccountId() == file.accountId)
                val existing = dao.file(file.key)?.localPath?.let(::File)
                if (existing != null && VerifiedMediaCache.valid(existing, file.model())) {
                    verifying()
                    existing
                } else provider.download(file.model()) { progress(it) }.also { verifying() }
            }
        }) { cached ->
            check(provider.currentAccountId() == file.accountId)
            ready(cached)
        }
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
            rebuildLocked(chat)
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

    suspend fun restoreDestination(): Boolean {
        destination.value = null
        val account = provider.currentAccountId()
        val id = preferences.destination(account)
        if (id == 0L) return false
        destination.value = provider.verifyDestination(id)
        seedFolderAssociations(account, id)
        return true
    }
    suspend fun selectDestination(id: Long) = destinationMutex.withLock {
        val account = provider.currentAccountId()
        val verified = provider.verifyDestination(id)
        val backup = preferences.backup.first()
        if (backup.account == account && backup.chat != id) {
            preferences.backup(backup.copy(enabled = false, paused = true))
            transfers.cancelAllWorkByTag(BackupRepository.TAG)
        }
        preferences.destination(account, verified.id)
        preferences.creationPending(account, false)
        destination.value = verified
    }
    suspend fun createDestination() = destinationMutex.withLock {
        val account = provider.currentAccountId()
        check(preferences.destination(account) == 0L) { "A storage destination is already configured. Restore it before creating another." }
        val candidates = provider.discoverDestinations()
        check(candidates.isEmpty()) { "A TeleVault channel already exists. Choose it from Find existing storage to avoid duplicates." }
        check(!preferences.creationPending(account)) { "A previous creation attempt has an uncertain result. Find existing storage in Telegram before trying again; automatic channel recreation is disabled." }
        preferences.creationPending(account, true)
        val backup = preferences.backup.first()
        if (backup.account == account) preferences.backup(backup.copy(enabled = false, paused = true))
        val created = provider.createDestination()
        preferences.destination(account, created.id)
        preferences.creationPending(account, false)
        destination.value = created
    }
    fun files(account: Long, chat: Long) = dao.observeFiles(account, chat)
    fun storageStats(account: Long, chat: Long): Flow<CloudStorageStats> = if (account == 0L || chat == 0L) flowOf(CloudStorageStats(0, 0L)) else dao.observeStorageStats(account, chat)
    fun folders(account: Long, chat: Long) = dao.observeFolders(account, chat)
    fun transfers(account: Long) = dao.observeTransfers(account)

    // --- Albums ---
    fun albumsWithCount(account: Long): Flow<List<AlbumWithCount>> =
        if (account == 0L) flowOf(emptyList()) else dao.observeAlbumsWithCount(account)

    fun albumItems(albumId: String): Flow<List<AlbumItemEntity>> =
        dao.observeAlbumItems(albumId)

    suspend fun createAlbum(account: Long, rawName: String, initialItems: List<AlbumItemEntity> = emptyList()): String = withContext(Dispatchers.IO) {
        val name = rawName.trim().takeIf { it.isNotBlank() } ?: "Untitled Album"
        val albumId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val coverKey = initialItems.firstOrNull()?.mediaKey
        dao.insertAlbum(AlbumEntity(albumId, account, name, now, coverKey))
        if (initialItems.isNotEmpty()) {
            dao.insertAlbumItems(initialItems.map { it.copy(albumId = albumId) })
        }
        albumId
    }

    suspend fun renameAlbum(account: Long, albumId: String, rawName: String) = withContext(Dispatchers.IO) {
        val name = rawName.trim().takeIf { it.isNotBlank() } ?: "Untitled Album"
        dao.renameAlbum(account, albumId, name)
    }

    suspend fun deleteAlbum(account: Long, albumId: String) = withContext(Dispatchers.IO) {
        dao.deleteAlbum(account, albumId)
    }

    suspend fun addItemsToAlbum(account: Long, albumId: String, items: List<AlbumItemEntity>): AlbumMembershipResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext AlbumMembershipResult(0, 0)
        val inserted = dao.insertAlbumItems(items.map { it.copy(albumId = albumId) })
        val added = inserted.count { it != -1L }
        val album = dao.album(account, albumId)
        if (album != null && album.coverMediaKey == null) {
            dao.updateAlbumCover(account, albumId, items.first().mediaKey)
        }
        AlbumMembershipResult(added, items.size - added)
    }

    suspend fun removeItemsFromAlbum(account: Long, albumId: String, mediaKeys: List<String>) = withContext(Dispatchers.IO) {
        if (mediaKeys.isEmpty()) return@withContext
        dao.removeAlbumItems(albumId, mediaKeys)
        val album = dao.album(account, albumId)
        if (album != null && album.coverMediaKey in mediaKeys) {
            val remaining = dao.albumItems(albumId)
            dao.updateAlbumCover(account, albumId, remaining.firstOrNull()?.mediaKey)
        }
    }

    fun binnedMedia(account: Long): Flow<List<BinnedMediaEntity>> =
        if (account == 0L) flowOf(emptyList()) else dao.observeBinnedMedia(account)

    suspend fun moveToBin(account: Long, chat: Long, items: List<BinnedMediaEntity>): BinMoveResult = withContext(Dispatchers.IO) {
        if (account == 0L || items.isEmpty()) return@withContext BinMoveResult(0, 0)
        val scoped = items.map { it.copy(accountId = account, chatId = chat) }.distinctBy { it.mediaKey }
        val inserted = dao.insertBinnedMedia(scoped)
        val moved = inserted.count { it != -1L }
        BinMoveResult(moved, scoped.size - moved)
    }

    suspend fun restoreFromBin(account: Long, mediaKeys: List<String>): BinRestoreResult = withContext(Dispatchers.IO) {
        if (account == 0L || mediaKeys.isEmpty()) return@withContext BinRestoreResult(0, 0, 0)
        val existing = dao.binnedMedia(account).filter { it.mediaKey in mediaKeys.toSet() }
        mediaKeys.chunked(400).forEach { dao.deleteBinnedMedia(account, it) }
        var missingLocal = 0
        var missingCloud = 0
        existing.forEach { item ->
            if (item.deviceUri != null) {
                val stillThere = runCatching {
                    context.contentResolver.query(item.deviceUri.toUri(), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
                }.getOrDefault(false)
                if (!stillThere) missingLocal++
            }
            if (item.cloudKey != null && dao.file(item.cloudKey) == null) missingCloud++
        }
        BinRestoreResult(existing.size, missingLocal, missingCloud)
    }

    suspend fun planPermanentDelete(
        account: Long,
        mediaKeys: List<String>,
    ): PermanentDeleteResult = withContext(Dispatchers.IO) {
        val wanted = mediaKeys.toSet()
        val items = dao.binnedMedia(account).filter { it.mediaKey in wanted }

        val albumCloudRefCounts = mutableMapOf<String, Int>()
        val binnedCloudRefCounts = mutableMapOf<Pair<String, String>, Int>()

        items.mapNotNull { it.cloudKey }
            .distinct()
            .forEach { cloudKey ->
                albumCloudRefCounts[cloudKey] =
                    dao.albumMediaKeysForCloud(cloudKey).count { it !in wanted }

                items.filter { it.cloudKey == cloudKey }.forEach { item ->
                    binnedCloudRefCounts[cloudKey to item.mediaKey] =
                        dao.binnedMediaKeysForCloud(account, cloudKey)
                            .count { it != item.mediaKey && it !in wanted }
                }
            }

        val plan = BinPolicy.planPermanentDelete(
            items = items,
            albumCloudRefCounts = albumCloudRefCounts,
            binnedCloudRefCounts = binnedCloudRefCounts,
        )

        val cloudFiles = plan.deleteCloudKeys.mapNotNull { dao.file(it) }

        PermanentDeleteResult(
            localUris = plan.deleteLocalUris,
            cloudFiles = cloudFiles,
            preservedCloud = plan.preserveCloudKeys.size,
            mediaKeys = plan.mediaKeys,
        )
    }

    suspend fun finishPermanentDelete(account: Long, result: PermanentDeleteResult, deleteCloud: Boolean) = operationGate.withPermit {
        result.mediaKeys.chunked(400).forEach { keys ->
            dao.removeAlbumItemsByMediaKeys(keys)
            dao.deleteBinnedMedia(account, keys)
        }
        if (deleteCloud) {
            for (file in result.cloudFiles) {
                if (provider.currentAccountId() != file.accountId) continue
                if (dao.binnedMediaKeysForCloud(account, file.key).isNotEmpty()) continue
                if (dao.albumMediaKeysForCloud(file.key).isNotEmpty()) continue
                provider.delete(file.model())
                dao.deleteFile(file.key)
            }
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
        if (account == 0L || chat == 0L || sourceUris.isEmpty()) flowOf(emptyList())
        else dao.observeGalleryTransfers(account, chat, sourceUris.distinct().take(500))

    suspend fun createFolder(parentId: String?, rawName: String) = withContext(Dispatchers.IO) {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before creating folders." }
        provider.verifyDestination(chat.id)
        val name = validFolderName(rawName)
        if (parentId != null) requireNotNull(dao.managedFolder(account, chat.id, parentId)) { "The parent folder is no longer available." }
        val parentPath = parentId?.let { folderPath(account, chat.id, it) }.orEmpty()
        require((if (parentPath.isBlank()) name else "$parentPath/$name").length <= 100) { "This folder would exceed the metadata path limit." }
        require(dao.siblingNamed(account, chat.id, parentId, name.lowercase()) == null) { "A folder with this name already exists here." }
        val now = System.currentTimeMillis()
        dao.insertFolder(ManagedFolderEntity(UUID.randomUUID().toString(), account, chat.id, parentId,
            name, name.lowercase(), now, now))
    }

    suspend fun renameFolder(folderId: String, rawName: String) = operationGate.withPermit {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before renaming folders." }
        provider.verifyDestination(chat.id)
        val folder = requireNotNull(dao.managedFolder(account, chat.id, folderId)) { "This folder is no longer available." }
        val name = validFolderName(rawName)
        require(dao.duplicateSibling(account, chat.id, folder.parentId, folder.id, name.lowercase()) == null) { "A folder with this name already exists here." }
        val journal = "folder_rename_${folder.id}"
        dao.metadata(AppMetadataEntity(journal, name))
        applyFolderRename(account, chat.id, folder, name, journal)
    }

    private suspend fun applyFolderRename(account: Long, chat: Long, folder: ManagedFolderEntity, name: String, journal: String) {
        val sibling = dao.duplicateSibling(account, chat, folder.parentId, folder.id, name.lowercase())
        require(sibling == null) { "A folder with this name already exists here." }
        dao.upsertFolder(folder.copy(name = name, normalizedName = name.lowercase(), modifiedAt = System.currentTimeMillis()))
        val all = dao.observeFolders(account, chat).first()
        val descendants = buildList {
            fun visit(parent: String) { add(parent); all.filter { it.parentId == parent }.forEach { visit(it.id) } }
            visit(folder.id)
        }
        try {
            for (id in descendants) {
                val target = folderPath(account, chat, id)
                for (file in dao.filesInFolder(account, chat, id)) {
                    val updated = updateCloudFolder(file, target)
                    dao.assignFolder(file.key, id, target)
                    // Keep the durable file reference and verified local copy unchanged.
                    check(updated.id == file.id && updated.messageId == file.messageId && updated.sha256 == file.sha256)
                }
            }
            dao.deleteMetadata(journal)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw IllegalStateException("Folder rename is incomplete. Its recovery marker is saved; rebuild the cloud index when Telegram is available to finish it safely.", error)
        }
    }

    private suspend fun resumeFolderRenames(account: Long, chat: Long) {
        val rows = dao.observeMetadataPrefix("folder_rename_").first()
        for (row in rows) {
            val id = row.key.removePrefix("folder_rename_")
            val folder = dao.managedFolder(account, chat, id) ?: continue
            applyFolderRename(account, chat, folder, validFolderName(row.value), row.key)
        }
    }

    suspend fun moveFile(file: CloudFileEntity, folderId: String?) = operationGate.withPermit {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before moving files." }
        check(file.accountId == account && file.chatId == chat.id) { "Reconnect the account and destination that own this file." }
        provider.verifyDestination(chat.id)
        val destinationFolder = folderId?.let { requireNotNull(dao.managedFolder(account, chat.id, it)) { "The destination folder is no longer available." } }
        val path = folderId?.let { folderPath(account, chat.id, it) }.orEmpty()
        val updated = updateCloudFolder(file, path)
        check(updated.id == file.id && updated.messageId == file.messageId && updated.sha256 == file.sha256 && updated.folder == path) {
            "Telegram did not confirm the folder metadata update. Rebuild your cloud index before retrying."
        }
        dao.assignFolder(file.key, destinationFolder?.id, path)
    }

    private suspend fun folderPath(account: Long, chat: Long, id: String): String {
        val folder = requireNotNull(dao.managedFolder(account, chat, id)) { "This folder no longer exists." }
        val parts = mutableListOf(folder.name)
        var parent = folder.parentId
        var remaining = 32
        while (parent != null) {
            check(remaining-- > 0) { "Invalid circular folder structure." }
            val row = requireNotNull(dao.managedFolder(account, chat, parent)) { "The parent folder is missing." }
            parts.add(row.name)
            parent = row.parentId
        }
        return parts.asReversed().joinToString("/").also { require(it.length <= 100) { "Folder path exceeds the metadata limit." } }
    }

    private suspend fun updateCloudFolder(file: CloudFileEntity, path: String): CloudFile {
        val cooldownKey = "cooldown_${file.accountId}"
        val raw = dao.metadata(cooldownKey)?.value
        check(raw != "unknown") { "Telegram has an unknown active cooldown. Wait for the existing transfer status to clear before organizing files." }
        val deadline = BackupCooldown.deadline(raw)
        check(deadline == null || BackupCooldown.remainingMillis(deadline, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount()) == 0L) {
            "Telegram requested a cooldown. Wait for it to expire before organizing files."
        }
        try {
            return provider.updateFolder(file.model(), path)
        } catch (error: CloudOperationException) {
            if (error.rateLimited) {
                val value = error.retryAfterSeconds?.let { BackupCooldown.extend(raw, it, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount()) } ?: "unknown"
                dao.metadata(AppMetadataEntity(cooldownKey, value))
            }
            throw error
        }
    }

    private fun validFolderName(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 60 && it !in setOf(".", "..") && it.none { c -> c == '/' || c == '\\' || c.isISOControl() }) {
            "Use a folder name from 1 to 60 characters without slashes or control characters."
        }
    }

    private suspend fun ensureFolderPath(account: Long, chat: Long, path: String): String? {
        if (path.isBlank()) return null
        var parent: String? = null
        for (part in path.split('/')) {
            val name = validFolderName(part)
            val normalized = name.lowercase()
            var row = dao.siblingNamed(account, chat, parent, normalized)
            if (row == null) {
                val now = System.currentTimeMillis()
                row = ManagedFolderEntity(UUID.randomUUID().toString(), account, chat, parent, name, normalized, now, now)
                dao.insertFolder(row)
            }
            parent = row.id
        }
        return parent
    }

    private suspend fun seedFolderAssociations(account: Long, chat: Long) {
        for (file in dao.allFiles(account, chat)) {
            if (file.folder.isBlank() || file.folderId != null) continue
            val id = ensureFolderPath(account, chat, file.folder)
            dao.assignFolder(file.key, id, file.folder)
        }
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
            "The cloud index now contains this upload. Rebuild the index before retrying."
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
            "Stopped locally. Telegram may already have accepted this upload. Rebuild the cloud index to reconcile it." else null)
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
            try {
                withTimeout(45_000) { provider.auth.first { it.step !in setOf(AuthStep.STARTING, AuthStep.CLOSING) && (it.step != AuthStep.READY || it.accountId != 0L) } }
                check(provider.currentAccountId() == transfer.accountId) { "Reconnect the account that queued this transfer." }
                check(transfer.state == TransferState.QUEUED.name) { "This transfer was interrupted. Rebuild your cloud index before retrying." }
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
                    var lastPersistedBytes = -1L
                    var lastPersistedAt = 0L
                    val cloud = provider.upload(transfer.chatId, File(requireNotNull(transfer.stagedPath)), metadata,
                        onProgress = { uploaded ->
                            val bytes = uploaded.coerceIn(0, transfer.totalBytes)
                            val now = System.currentTimeMillis()
                            if (lastPersistedBytes < 0 || bytes == transfer.totalBytes || bytes - lastPersistedBytes >= 256 * 1024 || now - lastPersistedAt >= 750) {
                                dao.progress(id, bytes, transfer.totalBytes)
                                lastPersistedBytes = bytes
                                lastPersistedAt = now
                                onUploadProgress(bytes)
                            }
                        },
                        onPending = { messageId -> check(dao.pending(id, messageId) == 1) { "Transfer was cancelled after sending. Rebuild your index to reconcile." } })
                    ensureNotCancelled(id)
                    state(id, TransferState.VERIFYING)
                    dao.confirm(cloud, id)
                    clearUnknownCooldown(transfer.accountId)
                    onUploadConfirmed(transfer.totalBytes)
                    cleanupStage(transfer)
                } else {
                    val file = requireNotNull(dao.file(requireNotNull(transfer.cloudKey))) { "Rebuild the cloud index to locate this file." }
                    state(id, TransferState.DOWNLOADING)
                    val budget = preferences.values.first().cacheMb * 1024L * 1024
                    if (isLocallyAvailableAndValid(file)) {
                        state(id, TransferState.COMPLETED)
                        clearUnknownCooldown(transfer.accountId)
                        return@withContext
                    }
                    var retained = verifiedRetainedDownload(file, dao.file(file.key)?.localPath)
                    if (retained == null && file.size <= budget) mediaCache.useIfPresent(file.model(), budget) { cached ->
                        retained = retainVerifiedDownload(file, cached)
                    }
                    if (retained == null) {
                        val downloaded = provider.download(file.model()) { dao.progress(id, it.coerceAtMost(file.size), file.size) }
                        state(id, TransferState.VERIFYING)
                        require(downloaded.length() == file.size && hash(downloaded) == file.sha256) { "Download verification failed: size or SHA-256 does not match. This file has not been marked complete." }
                        ensureNotCancelled(id)
                        retained = retainVerifiedDownload(file, downloaded)
                    } else {
                        state(id, TransferState.VERIFYING)
                    }
                    ensureNotCancelled(id)
                    val verified = requireNotNull(retained)
                    require(verified.length() == file.size && hash(verified) == file.sha256) { "The retained download failed verification." }
                    val savedUri = saveMediaToDeviceStorage(file, verified)
                    dao.localPath(file.key, savedUri)
                    state(id, TransferState.COMPLETED)
                    clearUnknownCooldown(transfer.accountId)
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    val current = dao.transfer(id)
                    if (current != null && current.state !in TransferRules.terminal.map { it.name })
                        dao.state(id, TransferState.FAILED.name, "Transfer interrupted. Rebuild the cloud index before retrying; Telegram may have accepted an upload.")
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
                    dao.state(id, TransferState.FAILED.name, friendlyError(exception))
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
            context.contentResolver.openInputStream(original.sourceUri.toUri()).use { input ->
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
    private fun cleanupStage(transfer: TransferEntity) { transfer.stagedPath?.let { File(it).delete() } }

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
                val hashMatches = hash(candidate).equals(file.sha256, ignoreCase = true)
                if (candidate.isFile && candidate.length() == file.size && hashMatches) {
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
            val uri = context.contentResolver.insert(collectionUri, values)
                ?: throw java.io.IOException("Could not create storage entry for $name in $collectionUri")
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                    source.inputStream().use { input ->
                        input.copyTo(out, 256 * 1024)
                    }
                } ?: throw java.io.IOException("Could not write to MediaStore at $uri")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                // Normalize to EXTERNAL_CONTENT_URI so the URI matches what DeviceMediaRepository
                // returns from its MediaStore scan (EXTERNAL_CONTENT_URI vs EXTERNAL_PRIMARY).
                val fileId = android.content.ContentUris.parseId(uri)
                val canonicalCollection = when {
                    isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    else -> uri
                }
                android.content.ContentUris.withAppendedId(canonicalCollection, fileId)
            } catch (error: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw error
            }
        } else {
            // Before scoped storage, use the app-private durable download directory rather
            // than requesting broad public-storage write permission. Users can export through SAF.
            val targetFile = retainedDownload(file)
            targetFile.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) throw java.io.IOException("Could not create private download directory.")
            }
            val tempFile = File(targetFile.parentFile, "${targetFile.name}.partial_${System.currentTimeMillis()}")
            try {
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

        // Verify the saved file's size (always) and SHA-256 (only when the cloud record has one).
        // Do NOT verify hash when file.sha256 is null — that would always fail and delete the file.
        val digest = if (!file.sha256.isNullOrBlank()) MessageDigest.getInstance("SHA-256") else null
        var bytesRead = 0L
        val buffer = ByteArray(256 * 1024)
        val stream = if (savedUri.scheme == "content") {
            context.contentResolver.openInputStream(savedUri)
        } else {
            File(savedUri.path!!).inputStream()
        } ?: throw java.io.IOException("Could not open saved file for verification: $savedUri")

        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest?.update(buffer, 0, read)
                bytesRead += read
            }
        }
        val computedHash = digest?.digest()?.joinToString("") { "%02x".format(it) }
        val sizeOk = bytesRead == file.size
        val hashOk = computedHash == null || computedHash.equals(file.sha256, ignoreCase = true)
        if (!sizeOk || !hashOk) {
            if (savedUri.scheme == "content") {
                runCatching { context.contentResolver.delete(savedUri, null, null) }
            } else {
                File(savedUri.path!!).delete()
            }
            throw java.io.IOException("Verification of saved device copy failed: expected size ${file.size} and SHA-256 ${file.sha256 ?: "(none)"}, got $bytesRead and ${computedHash ?: "(none)"}")
        }

        if (android.os.Build.VERSION.SDK_INT >= 29) savedUri.toString() else requireNotNull(savedUri.path)
    }

    suspend fun rebuildIndex(chatId: Long = requireNotNull(destination.value).id) = operationGate.withPermit {
        val account = provider.currentAccountId()
        rebuildLocked(chatId)
    }
    private suspend fun rebuildLocked(chatId: Long) {
        val account = provider.currentAccountId()
        resumeFolderRenames(account, chatId)
        RebuildCloudIndex(provider, object : CloudIndexStore {
            override suspend fun writePage(files: List<CloudFile>, generation: String) {
                val entities = files.map {
                    val entity = CloudFileEntity.from(it)
                    val previous = dao.file(entity.key)
                    val folderId = ensureFolderPath(entity.accountId, entity.chatId, entity.folder)
                    entity.copy(indexGeneration = generation, folderId = folderId,
                        localPath = previous?.takeIf { old -> old.sha256 == it.sha256 }?.localPath)
                }
                dao.upsertFiles(entities)
            }
            override suspend fun finish(accountId: Long, chatId: Long, generation: String) {
                dao.pruneGeneration(accountId, chatId, generation)
            }
        }).run(account, chatId)
        dao.metadata(AppMetadataEntity("last_index_$account:$chatId", System.currentTimeMillis().toString()))
    }
    suspend fun delete(file: CloudFileEntity) = operationGate.withPermit {
        check(provider.currentAccountId() == file.accountId)
        provider.delete(file.model())
        dao.deleteFile(file.key)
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
    suspend fun cacheBytes(): Long = mediaCache.bytes() + thumbnailCache.bytes()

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
                localSha256.lowercase(), photo.size) ?: return@withPermit FreeUpSpacePolicy.SkipReason.CLOUD_METADATA_MISMATCH
            if (!FreeUpSpacePolicy.candidateVersionMatches(photo, upload.candidateSize, upload.candidateModifiedAt, upload.candidateGeneration))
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

    suspend fun trimCache() = mediaCache.trim(preferences.values.first().cacheMb * 1024L * 1024)
    suspend fun clearCache() = withContext(Dispatchers.IO) {
        SingletonImageLoader.get(context).memoryCache?.clear()
        SingletonImageLoader.get(context).diskCache?.clear()
        mediaCache.clear()
        thumbnailCache.clear()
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
        fun friendlyError(error: Throwable): String = when (error) {
            is SecurityException -> "Access to this file expired. Select it again in Android's file picker."
            is java.io.IOException -> "A file could not be read or written. Check free space and try again."
            is TimeoutCancellationException -> "The operation timed out. Check your connection and rebuild the cloud index before retrying an upload."
            else -> error.message?.take(280) ?: "The operation could not be completed. Please retry."
        }
    }
}
