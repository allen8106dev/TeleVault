package com.allen.televault.feature.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.*
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.data.repository.BackupRepository
import com.allen.televault.data.repository.BackupPreview
import com.allen.televault.domain.model.*
import com.allen.televault.domain.usecase.GalleryTransferSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class VaultViewModel @Inject constructor(val repository: VaultRepository, private val preferences: VaultPreferences, private val media: DeviceMediaRepository,
    private val backup: BackupRepository) : ViewModel() {
    data class AccountCooldownSnapshot(val accountId: Long, val raw: String?)
    val auth = repository.provider.auth
    val prefs = preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val destination = repository.destination.asStateFlow()
    val files = combine(auth, destination) { account, destination -> account.accountId to (destination?.id ?: 0) }
        .flatMapLatest { (account, chat) -> repository.files(account, chat) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val folders = combine(auth, destination) { account, destination -> account.accountId to (destination?.id ?: 0) }
        .flatMapLatest { (account, chat) -> repository.folders(account, chat) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val transfers = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { repository.transfers(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val devicePhotos = MutableStateFlow<List<DevicePhoto>>(emptyList())
    // Gallery badges depend on transfer state, not byte-by-byte progress. Suppress progress-only
    // Room emissions here. Query only history for the current 500-item MediaStore window instead
    // of deriving associations from the Backup screen's intentionally capped 300-row transfer feed.
    val galleryTransfers = combine(auth, destination, devicePhotos) { account, selected, photos ->
        Triple(account.accountId, selected?.id ?: 0L, photos.map { it.uri }.distinct().take(500))
    }.distinctUntilChanged().flatMapLatest { (account, chat, uris) ->
        repository.galleryTransfers(account, chat, uris)
    }.map(GalleryTransferSnapshot::forGalleryBadges)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val candidates = MutableStateFlow<List<Destination>>(emptyList())
    val cacheBytes = MutableStateFlow(0L)
    val backupPrefs = backup.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupPreferences())
    val backupCooldown = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { account ->
        (if (account == 0L) flowOf(null) else backup.cooldown(account)).map { AccountCooldownSnapshot(account, it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountCooldownSnapshot(0L, null))
    private val storageScope = combine(auth, destination) { a, d -> a.accountId to (d?.id ?: 0) }
    val backupCounts = storageScope.flatMapLatest { (a, d) -> backup.counts(a, d) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupCounts())
    val backupCandidates = storageScope.flatMapLatest { (a, d) -> backup.candidates(a, d) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val ambiguousBackupTransfers = storageScope.flatMapLatest { (a, d) -> backup.ambiguousTransfers(a, d) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val backupActivity = storageScope.flatMapLatest { (a, d) -> backup.activity(a, d) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "No backup scan yet")
    val backupThroughput = backup.throughput.asStateFlow()
    fun cooldownRemainingMillis(raw: String?) = backup.cooldownRemainingMillis(raw)
    val lastIndex = storageScope.flatMapLatest { (a, d) -> backup.indexStatus(a, d) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val backupPreview = MutableStateFlow<BackupPreview?>(null)
    val mediaAccess = MutableStateFlow(media.access())
    val viewing = MutableStateFlow(MediaViewState())
    val thumbnailPaths = MutableStateFlow<Map<String, String>>(emptyMap())
    val thumbnailErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    private var viewerJob: Job? = null
    private var devicePhotosJob: Job? = null
    private val thumbnailJobs = mutableMapOf<String, Job>()
    private val thumbnailFallbackJobs = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            auth.map { it.accountId }.distinctUntilChanged().collectLatest { account ->
                closeMedia()
                backupPreview.value = null
                if (account != 0L) {
                    try {
                        val restored = repository.restoreDestination()
                        if (!restored) discoverForRecovery()
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        // A stale local reference can happen after a destination was moved or
                        // account data was partially restored. Try account-scoped discovery;
                        // if Telegram is offline, preserve that error instead of showing empty.
                        try { discoverForRecovery() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (discoveryError: Exception) { message.value = VaultRepository.friendlyError(discoveryError) }
                    }
                } else {
                    repository.destination.value = null
                    candidates.value = emptyList()
                }
            }
        }
        loadDevicePhotos()
        refreshCache()
    }
    fun action(success: String? = null, block: suspend () -> Unit) {
        if (busy.value) { message.value = "Another operation is in progress. Please wait for it to finish."; return }
        viewModelScope.launch {
            busy.value = true
            try { block(); if (success != null) message.value = success }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { message.value = VaultRepository.friendlyError(error) }
            finally { busy.value = false }
        }
    }
    fun completeOnboarding() = action { preferences.completeOnboarding() }
    fun connect() { repository.provider.start() }
    fun authenticate(value: String) = action { repository.provider.submit(value) }
    fun cancelLogin() = action { repository.provider.cancelLogin() }
    fun logout() = action("Signed out. Your cloud files remain in Telegram.") { repository.logout() }
    private suspend fun discoverForRecovery() {
        candidates.value = repository.provider.discoverDestinations()
        if (candidates.value.isEmpty()) message.value = "No eligible TeleVault storage was found in your main or archived chats. No new channel was created. Enter its channel ID if known, or create storage only if this is a new vault."
        else message.value = "Found ${candidates.value.size} verified TeleVault storage destination${if (candidates.value.size == 1) "" else "s"}. Select the one you used before to restore its files."
    }
    fun discover() = action { discoverForRecovery() }
    fun select(id: Long) = action {
        repository.selectDestination(id)
        candidates.value = emptyList()
        try {
            repository.rebuildIndex(id)
            message.value = "Storage connected and cloud index rebuilt from Telegram."
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            message.value = "Storage connected, but recovery did not finish: ${VaultRepository.friendlyError(error)} Your existing local index was preserved; retry Rebuild cloud index when Telegram is available."
        }
    }
    fun createDestination() = action("Your private TeleVault channel is ready.") { repository.createDestination() }
    fun upload(uris: List<Uri>) { if (uris.isNotEmpty()) action {
        val count = repository.queueUpload(uris)
        message.value = if (count == 0) "These files are already queued or uploaded." else "$count ${if (count == 1) "file" else "files"} queued. Progress is shown in Files and Backup."
    } }
    fun download(file: CloudFileEntity) = action("Download queued. Save a copy after verification finishes.") { repository.queueDownload(file) }
    fun retry(id: String) = action { repository.retry(id) }
    fun cancel(id: String) = action { repository.cancel(id) }
    fun delete(file: CloudFileEntity) = action("Deleted from your Telegram storage.") { repository.delete(file) }
    fun createFolder(parentId: String?, name: String) = action("Folder created.") { repository.createFolder(parentId, name) }
    fun renameFolder(id: String, name: String) = action("Folder renamed.") { repository.renameFolder(id, name) }
    fun moveFile(file: CloudFileEntity, folderId: String?) = action("File moved without uploading it again.") { repository.moveFile(file, folderId) }
    fun rebuild() = action("Cloud index rebuilt from verified message metadata.") { repository.rebuildIndex() }
    fun export(file: CloudFileEntity, uri: Uri) = action("Verified copy saved to your chosen location.") { repository.export(file, uri) }
    fun open(file: CloudFileEntity) = action { repository.open(file) }
    fun theme(value: String) = action { preferences.theme(value) }
    fun wifi(value: Boolean) = action { preferences.wifi(value) }
    fun charging(value: Boolean) = action { preferences.charging(value) }
    fun refreshCache() { viewModelScope.launch { cacheBytes.value = repository.cacheBytes() } }
    fun thumbnailWindow(files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) {
        val wanted = files.associateBy { it.key }
        thumbnailJobs.keys.filter { it !in wanted }.forEach { key -> thumbnailJobs.remove(key)?.cancel(); thumbnailFallbackJobs.remove(key) }
        thumbnailPaths.value = thumbnailPaths.value.filterKeys { it in wanted }
        thumbnailErrors.value = thumbnailErrors.value.filterKeys { it in wanted }
        wanted.forEach { (key, file) ->
            val wantsFallback = key in visibleKeys
            if (key in thumbnailJobs && wantsFallback != (key in thumbnailFallbackJobs)) {
                thumbnailJobs.remove(key)?.cancel()
                thumbnailFallbackJobs.remove(key)
            }
            if (key in thumbnailPaths.value || key in thumbnailJobs || key in thumbnailErrors.value) return@forEach
            queueThumbnail(file, wantsFallback)
        }
    }
    private fun queueThumbnail(file: CloudFileEntity, allowFallback: Boolean) {
        val key = file.key
        if (allowFallback) thumbnailFallbackJobs.add(key) else thumbnailFallbackJobs.remove(key)
        val job = viewModelScope.launch {
            try {
                val path = repository.thumbnail(file, allowFullFallback = allowFallback)
                if (path != null) {
                    thumbnailPaths.value = thumbnailPaths.value + (key to path.path)
                    thumbnailErrors.value = thumbnailErrors.value - key
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { thumbnailErrors.value = thumbnailErrors.value + (key to VaultRepository.friendlyError(error)) }
            finally { if (thumbnailJobs[key] == coroutineContext[Job]) { thumbnailJobs.remove(key); thumbnailFallbackJobs.remove(key) } }
        }
        thumbnailJobs[key] = job
    }
    fun retryThumbnail(file: CloudFileEntity) {
        thumbnailErrors.value = thumbnailErrors.value - file.key
        thumbnailPaths.value = thumbnailPaths.value - file.key
        thumbnailJobs.remove(file.key)?.cancel()
        thumbnailFallbackJobs.remove(file.key)
        queueThumbnail(file, allowFallback = true)
    }
    fun clearCache() = action("Preview cache cleared.") { thumbnailJobs.values.forEach(Job::cancel); thumbnailJobs.clear(); thumbnailFallbackJobs.clear(); thumbnailPaths.value = emptyMap(); thumbnailErrors.value = emptyMap(); repository.clearCache(); cacheBytes.value = repository.cacheBytes() }
    fun loadDevicePhotos() {
        // Activity resume and the permission callback can arrive together. Keep one MediaStore
        // cursor traversal alive instead of launching duplicate scans of the same library.
        if (devicePhotosJob?.isActive == true) return
        devicePhotosJob = viewModelScope.launch {
            mediaAccess.value = media.access()
            try { devicePhotos.value = media.photos() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { devicePhotos.value = emptyList(); message.value = "Device media could not be read. Check photo access in Android Settings." }
        }
    }
    fun previewBackup(videos: Boolean, albums: Set<String>) = action { backupPreview.value = backup.preview(videos, albums) }
    fun enableBackup() = action("Automatic backup enabled. Android will schedule eligible files under your chosen constraints.") {
        backup.enable(requireNotNull(backupPreview.value)); backupPreview.value = null
    }
    fun disableBackup() = action { backup.disable() }
    fun pauseBackup(paused: Boolean) = action { backup.pause(paused) }
    fun refreshBackupCooldown(accountId: Long) {
        if (accountId != 0L) viewModelScope.launch(Dispatchers.IO) { backup.refreshCooldown(accountId) }
    }
    fun backupNow() = action("Backup scheduled. Network, charging and Android background limits still apply.") { backup.now() }
    fun retryBackups() = action { backup.retryFailed() }
    fun retryAmbiguousBackupAfterConfirmedAbsence(id: String, messageId: Long) = action("Retry scheduled after checking the Telegram storage channel.") {
        backup.retryAmbiguousAfterConfirmedAbsence(id, messageId)
    }
    fun cacheLimit(mb: Int) = action { preferences.cacheLimit(mb); repository.trimCache(); cacheBytes.value = repository.cacheBytes() }
    fun openMedia(file: CloudFileEntity) {
        viewerJob?.cancel()
        viewing.value = MediaViewState(key = file.key, total = file.size, phase = MediaViewPhase.PREPARING)
        viewerJob = viewModelScope.launch {
            try {
                repository.viewMedia(file,
                    progress = { viewing.value = viewing.value.copy(bytes = it, phase = MediaViewPhase.DOWNLOADING) },
                    verifying = { viewing.value = viewing.value.copy(phase = MediaViewPhase.VERIFYING) }) {
                    viewing.value = MediaViewState(file.key, it.path, bytes = file.size, total = file.size, phase = MediaViewPhase.READY)
                    awaitCancellation()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { viewing.value = MediaViewState(file.key, error = VaultRepository.friendlyError(error), total = file.size) }
        }
    }
    fun cancelMedia() { viewerJob?.cancel(); viewing.value = viewing.value.copy(error = "Download cancelled. Retry when ready.", phase = MediaViewPhase.PREPARING) }
    fun closeMedia() { viewerJob?.cancel(); viewerJob = null; viewing.value = MediaViewState() }
}

enum class MediaViewPhase { PREPARING, DOWNLOADING, VERIFYING, READY }

data class MediaViewState(
    val key: String = "", val path: String? = null, val error: String? = null,
    val bytes: Long = 0, val total: Long = 0, val phase: MediaViewPhase = MediaViewPhase.PREPARING,
)

internal fun CloudFileEntity.supportsInAppMediaViewer(): Boolean =
    mimeType.startsWith("image/") || mimeType.startsWith("video/")

internal fun mediaViewProgressText(isVideo: Boolean, state: MediaViewState): String = when (state.phase) {
    MediaViewPhase.PREPARING -> if (isVideo) "Preparing video for local playback..." else "Preparing verified image..."
    MediaViewPhase.DOWNLOADING -> "Downloading ${if (isVideo) "video" else "image"} · ${humanSize(state.bytes)} / ${humanSize(state.total)}"
    MediaViewPhase.VERIFYING -> "Verifying original size and SHA-256..."
    MediaViewPhase.READY -> "Preparing playback..."
}
