package com.allen.televault.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.net.toUri
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.VaultDao
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.model.CloudOperationException
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** Owns verified cloud media previews and thumbnail retrieval. The cache and operation gate are
 * shared with [VaultRepository] so preview and transfer behavior continues to use the same data. */
internal class CloudMediaRepository(
    private val context: Context,
    private val provider: CloudStorageProvider,
    private val dao: VaultDao,
    private val preferences: VaultPreferences,
    private val operationGate: BoundedOperationGate,
    private val mediaCache: VerifiedMediaCache,
    private val thumbnailCache: CloudThumbnailCache,
    private val persistCooldown: suspend (Long, Long?) -> Unit,
    private val verifiedRetainedDownload: suspend (CloudFileEntity, String?) -> File?,
) {
    private val thumbnailRequests = Semaphore(2)
    private val thumbnailFallbackBudget = ThumbnailFallbackBudget()

    suspend fun thumbnail(file: CloudFileEntity, allowFullFallback: Boolean): File? {
        check(provider.currentAccountId() == file.accountId) { "Reconnect the account that owns this media." }
        thumbnailCache.cached(file.model())?.let { return it }
        return thumbnailRequests.withPermit {
            check(provider.currentAccountId() == file.accountId) { "Reconnect the account that owns this media." }
            val current = dao.file(file.key) ?: file
            try { loadThumbnail(current, allowFullFallback) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val confirmedMissing = (error as? CloudOperationException)?.resourceMissing == true
                if (!confirmedMissing && !error.isStaleCloudReference()) throw error
                val refreshed = try { provider.resolve(current.model()) }
                catch (cancelled: CancellationException) { throw cancelled }
                // Resolve failures (for example, offline or access denied) do not prove the
                // indexed message is gone, so keep the Room row and let the UI expose Retry.
                if (refreshed == null) {
                    dao.deleteFileIfUnchanged(current.key, current.id, current.messageId)
                    return@withPermit null
                }
                if (refreshed.accountId != current.accountId || refreshed.chatId != current.chatId ||
                    refreshed.messageId != current.messageId || refreshed.id != current.id) throw error
                val entity = CloudFileEntity.from(refreshed).copy(
                    localPath = current.localPath.takeIf { current.sha256 == refreshed.sha256 },
                    indexGeneration = current.indexGeneration,
                    folderId = current.folderId.takeIf { current.folder == refreshed.folder },
                )
                dao.upsertFiles(listOf(entity))
                loadThumbnail(entity, allowFullFallback)
            }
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

    private fun Exception.isStaleCloudReference(): Boolean =
        message?.contains("metadata", ignoreCase = true) == true ||
            message?.contains("stored document", ignoreCase = true) == true

    private fun networkAvailable(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    suspend fun viewMedia(file: CloudFileEntity, progress: (Long) -> Unit, verifying: () -> Unit, ready: suspend (File) -> Unit) {
        check(provider.currentAccountId() == file.accountId)
        val current = dao.file(file.key) ?: file
        requireUnchangedMedia(file, current)
        try { viewMediaCurrent(current, progress, verifying, ready) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: CloudOperationException) {
            if (error.rateLimited) persistCooldown(file.accountId, error.retryAfterSeconds)
            if (!error.isStaleCloudReference()) throw error
            val refreshed = refreshCloudRecord(current) ?: throw error
            requireUnchangedMedia(current, refreshed)
            viewMediaCurrent(refreshed, progress, verifying, ready)
        }
        catch (error: Exception) {
            if (!error.isStaleCloudReference()) throw error
            val refreshed = refreshCloudRecord(current) ?: throw error
            requireUnchangedMedia(current, refreshed)
            viewMediaCurrent(refreshed, progress, verifying, ready)
        }
    }

    private fun requireUnchangedMedia(current: CloudFileEntity, refreshed: CloudFileEntity) {
        if (refreshed.id != current.id || refreshed.sha256 != current.sha256 || refreshed.size != current.size)
            throw IllegalStateException("Telegram metadata changed. The cloud index was refreshed; reopen this item to load its current version.")
    }

    private suspend fun viewMediaCurrent(file: CloudFileEntity, progress: (Long) -> Unit, verifying: () -> Unit, ready: suspend (File) -> Unit) {
        val savedLocalPath = file.localPath
        val retained = verifiedRetainedDownload(file, savedLocalPath)
        if (retained != null) {
            check(provider.currentAccountId() == file.accountId)
            ready(retained)
            return
        }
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
                val existing = savedLocalPath?.let(::File)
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

    suspend fun cacheBytes(): Long = mediaCache.bytes() + thumbnailCache.bytes()
    suspend fun trimCache(maxBytes: Long) {
        mediaCache.trim(maxBytes)
        thumbnailCache.trim()
    }
    suspend fun clearCache() {
        mediaCache.clear()
        thumbnailCache.clear()
    }
}
