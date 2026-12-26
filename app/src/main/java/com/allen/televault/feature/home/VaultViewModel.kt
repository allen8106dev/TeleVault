package com.allen.televault.feature.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.*
import com.allen.televault.data.people.PeopleRepository
import com.allen.televault.data.people.PeopleSnapshot
import com.allen.televault.data.people.PeopleProgress
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.data.repository.BackupRepository
import com.allen.televault.data.repository.CollectionsRepository
import com.allen.televault.data.repository.BackupPreview
import com.allen.televault.data.repository.TelegramCacheCleanupPolicy
import com.allen.televault.core.security.TelegramApiCredentialsStore
import com.allen.televault.feature.backup.BackupFeatureState
import com.allen.televault.feature.photos.PhotosThumbnailState
import com.allen.televault.domain.model.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.*
import android.os.Build
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class VaultViewModel @Inject constructor(val repository: VaultRepository, private val preferences: VaultPreferences, private val media: DeviceMediaRepository,
    private val recovery: com.allen.televault.data.repository.LibraryRecovery,
    private val backup: BackupRepository, private val collections: CollectionsRepository, private val savedStateHandle: SavedStateHandle,
    private val telegramApiCredentials: TelegramApiCredentialsStore, private val peopleRepository: PeopleRepository, private val peopleAutomation: com.allen.televault.data.people.PeopleAutomation) : ViewModel() {
    private val selectedStorage = com.allen.televault.core.common.storageScope(repository.provider.auth, repository.destination)
    val libraryCopies = selectedStorage.flatMapLatest { (account, chat) ->
        recovery.copies(account, chat).onStart { emit(emptyList()) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val dailyLibrary = selectedStorage.flatMapLatest { (account, chat) ->
        recovery.automatic(account, chat).onStart { emit(false) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun stopLibraryCopies(account: Long, chat: Long) = action { recovery.disable(account, chat) }

    fun saveLibrary(account: Long, chat: Long, password: CharArray, daily: Boolean) =
        action("Library copy queued. Check Backup for verified completion.") {
            recovery.save(account, chat, password, devicePhotos.value, daily)
        }

    fun restoreLibrary(file: CloudFileEntity, password: CharArray) = action {
        message.value = recovery.restore(file, password, devicePhotos.value)
    }

    val people = selectedStorage.flatMapLatest { (account, chat) -> peopleRepository.observe(account, chat).onStart { emit(PeopleSnapshot(account, chat)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PeopleSnapshot())
    val peopleProgress = peopleRepository.progress.asStateFlow()
    val peopleScanStats = selectedStorage.flatMapLatest { (account, chat) -> peopleRepository.scanStats(account, chat).onStart { emit(com.allen.televault.data.people.PeopleScanStats()) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.allen.televault.data.people.PeopleScanStats())
    val peopleReview = MutableStateFlow<com.allen.televault.data.people.PeopleReview?>(null)
    val peopleReviewLoading = MutableStateFlow(false)
    val peopleReviewError = MutableStateFlow<String?>(null)
    val peopleMatchProgress = peopleRepository.matchProgress.asStateFlow()
    @Volatile private var peopleReviewRequest = 0L
    private var reviewJob: Job? = null
    private var reviewVisible = emptySet<String>()
    private var reviewScope: Pair<Long, Long>? = null
    private var peopleReviewOpen = false
    fun reviewPeople(visible: Set<String>) {
        peopleReviewOpen = true
        val account = auth.value.accountId; val chat = destination.value?.id ?: 0L
        if (reviewJob?.isActive == true && reviewVisible == visible && reviewScope == (account to chat)) return
        reviewJob?.cancel()
        val request = ++peopleReviewRequest
        reviewVisible = visible.toSet()
        reviewScope = account to chat
        peopleReviewLoading.value = true
        peopleReviewError.value = null
        reviewJob = viewModelScope.launch {
            try {
                val candidate = peopleRepository.review(account, chat, visible,
                    onCandidate = { ready -> withContext(Dispatchers.Main.immediate) {
                        if (peopleReviewRequest == request && peopleReviewOpen && auth.value.accountId == account && destination.value?.id == chat)
                            peopleReview.value = ready
                    } })
                if (peopleReviewRequest == request && auth.value.accountId == account && destination.value?.id == chat) peopleReview.value = candidate
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (auth.value.accountId == account && destination.value?.id == chat)
                    peopleReviewError.value = "Could not check the remaining matches. Try again."
            } finally { if (currentCoroutineContext().isActive && peopleReviewRequest == request) peopleReviewLoading.value = false }
        }
    }
    fun answerPeopleReview(same: Boolean) {
        val pair = peopleReview.value ?: return
        reviewJob?.cancel()
        peopleReview.value = null
        action {
            check(auth.value.accountId == pair.first.accountId && destination.value?.id == pair.first.chatId)
            peopleRepository.answerReview(pair.first.accountId, pair.first.chatId, pair, same)
            if (peopleReviewOpen) reviewPeople(reviewVisible)
            peopleAutomation.requestGrouping(pair.first.accountId, pair.first.chatId)
        }
    }
    fun skipPeopleReview() {
        val pair = peopleReview.value ?: return
        reviewJob?.cancel()
        peopleReview.value = null
        action {
            check(auth.value.accountId == pair.first.accountId && destination.value?.id == pair.first.chatId)
            peopleRepository.skipReview(pair.first.accountId, pair.first.chatId, pair)
            if (peopleReviewOpen) reviewPeople(reviewVisible)
        }
    }
    fun deferPeopleReview() {
        val pair = peopleReview.value ?: return
        reviewJob?.cancel()
        peopleReview.value = null
        action {
            check(auth.value.accountId == pair.first.accountId && destination.value?.id == pair.first.chatId)
            peopleRepository.deferReview(pair.first.accountId, pair.first.chatId, pair)
            if (peopleReviewOpen) reviewPeople(reviewVisible)
            peopleAutomation.requestGrouping(pair.first.accountId, pair.first.chatId)
        }
    }
    fun resumePeopleReview() = action {
        peopleRepository.resumeReview(auth.value.accountId, destination.value?.id ?: 0L)
        reviewJob?.cancel()
        if (peopleReviewOpen) reviewPeople(reviewVisible)
    }
    fun stopPeopleReview() {
        peopleReviewRequest++
        peopleReviewOpen = false
        reviewJob?.cancel(); reviewJob = null
        peopleReviewLoading.value = false
    }
    fun peopleCover(face: FaceSampleEntity, deviceUri: String?): Flow<ByteArray?> = flow {
        fun current() = auth.value.accountId == face.accountId && destination.value?.id == face.chatId
        if (!current()) { emit(null); return@flow }
        emitAll(peopleRepository.cover(face, deviceUri).map { if (current()) it else null })
    }
    fun enablePeople(includeCloud: Boolean) = action {
        peopleAutomation.enable(auth.value.accountId, destination.value?.id ?: 0L, includeCloud)
    }
    fun pausePeople(paused: Boolean) = action {
        peopleAutomation.pause(auth.value.accountId, destination.value?.id ?: 0L, paused)
    }
    fun renamePerson(id: String, name: String) = action { peopleRepository.rename(auth.value.accountId, destination.value?.id ?: 0L, id, name) }
    fun separateFace(id: String) = action { peopleRepository.separate(auth.value.accountId, destination.value?.id ?: 0L, id) }
    fun mergePeople(source: String, target: String) = action { peopleRepository.merge(auth.value.accountId, destination.value?.id ?: 0L, source, target) }
    fun forgetPeople() {
        val account = auth.value.accountId; val chat = destination.value?.id ?: 0L
        action { peopleAutomation.forget(account, chat) }
    }
    data class FilesSnapshot(val loaded: Boolean = false, val items: List<CloudFileEntity> = emptyList(), val accountId: Long = 0, val chatId: Long = 0) {
        fun loadedFor(account: Long, chat: Long) = loaded && accountId == account && chatId == chat
    }
    val auth = repository.provider.auth
    val accountInfo = repository.provider.accountInfo
    val prefs = preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val destination = repository.destination.asStateFlow()
    val starredFiles = selectedStorage.flatMapLatest { (account, chat) -> repository.starredFiles(account, chat).onStart { emit(emptySet()) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    fun starFile(file: CloudFileEntity, starred: Boolean) = action { repository.starFile(file, starred) }
    val storageStats = selectedStorage.flatMapLatest { (account, chat) -> repository.storageStats(account, chat) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudStorageStats(0, 0L))
    val filesSnapshot = scopedFileSnapshots(selectedStorage, repository::files)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FilesSnapshot())
    val files = filesSnapshot.map { it.items }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val folders = selectedStorage.flatMapLatest { (account, chat) -> repository.folders(account, chat) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val transfers = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { repository.transfers(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val albums = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { collections.albumsWithCount(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val binnedMedia = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { collections.binnedMedia(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    enum class MediaAction { AddToAlbum, FreeUpSpace, Bin, Download, Share }
    enum class MediaIndexState { LOADING, READY, FAILED }
    val highlightedMediaAction = MutableStateFlow<MediaAction?>(null)
    val devicePhotos = MutableStateFlow<List<DevicePhoto>>(emptyList())
    val mediaIndexState = MutableStateFlow(MediaIndexState.LOADING)
    val mediaIndexRefreshing = MutableStateFlow(false)
    val mediaIndexRefreshFailed = MutableStateFlow(false)
    data class FreeSpaceItem(val photo: DevicePhoto, val cloud: CloudFileEntity, val sha256: String)
    data class FreeSpaceState(
        val scanId: Long = 0,
        val scanning: Boolean = false, val scanned: Int = 0, val total: Int = 0,
        val eligible: List<FreeSpaceItem> = emptyList(), val skipped: Int = 0,
        val skipReasons: Map<FreeUpSpacePolicy.SkipReason, Int> = emptyMap(),
        val selectedUris: Set<String> = emptySet(), val result: String? = null,
    ) {
        // A restored original may have no gallery cloud link until its tile enters the viewport.
        // This evidence only opens review. The review scan and pre-consent checks still run.
        fun coversSelection(requestId: Long?, items: List<GallerySelectable>, photos: Map<String, DevicePhoto>,
            files: Map<String, CloudFileEntity>, account: Long, chat: Long): Boolean {
            if (!finishedScan(requestId) || items.isEmpty() || account == 0L || chat == 0L) return false
            val verified = eligible.associateBy { it.photo.uri }
            return items.all { item ->
                val uri = item.deviceUri ?: return@all false
                val proof = verified[uri] ?: return@all false
                val current = files[proof.cloud.key] ?: return@all false
                proof.photo == photos[uri] && GalleryLocalCopyPolicy.isDeviceMediaUri(uri) &&
                    proof.cloud.accountId == account && proof.cloud.chatId == chat &&
                    (item.cloudKey == null || item.cloudKey == proof.cloud.key) &&
                    FreeUpSpacePolicy.refreshedReference(proof.cloud, current.model()) != null
            }
        }

        fun finishedScan(requestId: Long?): Boolean = requestId != null && scanId == requestId && !scanning && result != null
    }
    val freeSpace = MutableStateFlow(FreeSpaceState())
    private var freeSpaceJob: Job? = null
    private var freeSpaceScanId = 0L
    /** Session-only, cryptographically verified local/cloud matches; no Room or file state is changed. */
    val galleryContentMatches = MutableStateFlow<Map<String, DevicePhoto>>(emptyMap())
    private val galleryReconciliationJobs = mutableMapOf<String, Job>()
    private val attemptedGalleryReconciliation = linkedSetOf<String>()
    private val galleryReconciliationSemaphore = kotlinx.coroutines.sync.Semaphore(1)
    private var galleryReconciliationScope: Pair<Long, Long>? = null
    // Gallery badges depend on transfer state, not byte-by-byte progress. Suppress progress-only
    // Room emissions here. Query only history for the current 500-item MediaStore window instead
    // of deriving associations from the Backup screen's intentionally capped 300-row transfer feed.
    val galleryTransfers = combine(auth, destination, devicePhotos) { account, selected, photos ->
        Triple(account.accountId, selected?.id ?: 0L, photos.map { it.uri }.distinct().take(500))
    }.distinctUntilChanged().flatMapLatest { (account, chat, uris) ->
        repository.galleryTransfers(account, chat, uris)
    }.map(GalleryTransferSnapshot::forGalleryBadges)
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val candidates = MutableStateFlow<List<Destination>>(emptyList())
    val cacheBytes = MutableStateFlow(0L)
    private val backupFeature = BackupFeatureState(viewModelScope, auth, destination, backup, transfers)
    val backupPrefs get() = backupFeature.preferences
    val backupCooldown get() = backupFeature.cooldown
    val backupCounts get() = backupFeature.counts
    val ambiguousBackupTransfers get() = backupFeature.ambiguousTransfers
    val backupTransfers get() = backupFeature.transferHistory
    val backupActivity get() = backupFeature.activity
    val backupThroughput get() = backupFeature.throughput
    fun cooldownRemainingMillis(raw: String?) = backupFeature.cooldownRemainingMillis(raw)
    val lastIndex get() = backupFeature.lastIndex
    val backupPreview get() = backupFeature.preview
    val mediaAccess = MutableStateFlow(media.access())
    val viewing = MutableStateFlow(MediaViewState())
    private val photosThumbnails = PhotosThumbnailState(viewModelScope, repository::thumbnail, VaultRepository::friendlyError)
    fun thumbnailState(key: String) = photosThumbnails.state(key)
    private var viewerJob: Job? = null
    @Volatile private var viewerGeneration = 0L
    private var devicePhotosJob: Job? = null
    private var galleryIndexCheckpoint: MediaGenerationCheckpoint? = null
    private var galleryIndexAccess: MediaAccess? = null
    private var galleryIndexLoaded = false
    private val mediaChangeVersion = AtomicLong(0)
    private var indexedMediaChangeVersion: Long? = null
    private var mediaChangeRegistration: AutoCloseable? = null

    init {
        viewModelScope.launch {
            combine(auth, destination) { account, chat -> account.accountId to (chat?.id ?: 0L) }.distinctUntilChanged().collect {
                reviewJob?.cancel()
                peopleReviewRequest++
                peopleReview.value = null
                peopleReviewOpen = false
                peopleReviewLoading.value = false
                peopleReviewError.value = null
            }
        }
        mediaChangeRegistration = runCatching { media.observeChanges { mediaChangeVersion.incrementAndGet() } }.getOrNull()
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
        viewModelScope.launch {
            auth.map { it.accountId }.distinctUntilChanged().collectLatest { account ->
                if (account == 0L) return@collectLatest
                while (currentCoroutineContext().isActive) {
                    try {
                        repository.cleanupCompletedUploadStages(account)
                    }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Keep transfer state intact if storage cleanup fails. */ }
                    delay(TelegramCacheCleanupPolicy.CHECK_INTERVAL_MILLIS)
                }
            }
        }
        viewModelScope.launch {
            combine(auth, destination) { account, selected -> account.accountId to selected?.id }
                .distinctUntilChanged()
                .collectLatest { (account, chat) ->
                    if (account == 0L || chat == null || chat == 0L || auth.value.step != AuthStep.READY) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        try {
                            if (viewing.value.key.isEmpty()) repository.trimTelegramMediaCache(account, chat)
                        }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Cleanup is best effort; it must not interrupt Telegram or transfers. */ }
                        delay(TelegramCacheCleanupPolicy.CHECK_INTERVAL_MILLIS)
                    }
                }
        }
        loadDevicePhotos()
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
    suspend fun shouldAskForNotifications(): Boolean {
        if (preferences.notificationPromptShown()) return false
        preferences.markNotificationPromptShown()
        return true
    }
    fun browseWithoutSetup() = action { preferences.completeOnboarding(setup = false) }
    fun completeOnboarding() = action { preferences.completeOnboarding() }
    fun completeSetup(onComplete: () -> Unit = {}) = action { preferences.completeSetup(); onComplete() }
    fun connect() { repository.provider.start() }
    fun configureTelegramApi(apiId: String, apiHash: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                telegramApiCredentials.save(apiId, apiHash)
                repository.provider.start()
                message.value = "Connecting to Telegram..."
            } catch (_: Exception) {
                message.value = "Could not save these credentials. Check the API ID and 32-character hash and try again."
            }
        }
    }
    fun authenticate(value: String) = action { repository.provider.submit(value) }
    fun cancelLogin() = action { repository.provider.cancelLogin() }
    fun logout() = action("Signed out. Your cloud files remain in Telegram.") { repository.logout() }
    private suspend fun discoverForRecovery(query: String = "", showEmpty: Boolean = false) {
        val account = auth.value.accountId
        val name = query.trim()
        val reference = name.toLongOrNull()?.takeIf { it < 0L }
        val matches = when {
            name.isEmpty() -> repository.provider.discoverDestinations()
            // Still accept an exact saved reference without requiring an ID in the UI.
            reference != null -> listOf(repository.provider.verifyDestination(reference))
            else -> repository.provider.searchDestinations(name)
        }
        if (account != auth.value.accountId) return
        candidates.value = matches
        if (showEmpty && matches.isEmpty()) message.value = "No private storage found. Try another name."
    }
    fun searchStorage(name: String) = action { discoverForRecovery(name, showEmpty = true) }
    fun select(id: Long) = action {
        repository.selectDestination(id)
        candidates.value = emptyList()
        try {
            repository.rebuildIndex(id)
            message.value = "Storage connected. Your library is ready."
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            message.value = "Storage connected. Sync your library again when Telegram is available."
        }
    }
    fun createDestination(name: String = "") = action {
        repository.createDestination(name)
        candidates.value = emptyList()
        try {
            repository.rebuildIndex()
            message.value = "Your storage is ready."
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message.value = "Storage created. Sync your library to finish setup." }
    }
    fun upload(uris: List<Uri>) { if (uris.isNotEmpty()) action {
        val count = repository.queueUpload(uris)
        message.value = if (count == 0) "These files are already queued or uploaded." else "$count ${if (count == 1) "file" else "files"} queued. Progress is shown in Files and Backup."
    } }
    fun download(file: CloudFileEntity) = action {
        if (repository.isLocallyAvailableAndValid(file)) {
            message.value = "This file is already downloaded and available on your device."
        } else {
            repository.queueDownload(file)
            message.value = "Download queued. Media will be saved to device storage."
        }
    }
    fun retry(id: String) = action { repository.retry(id) }
    fun cancel(id: String) = action { repository.cancel(id) }
    fun delete(file: CloudFileEntity) = action("Deleted from your Telegram storage.") { repository.delete(file) }
    fun createFolder(parentId: String?, name: String) = action("Folder created.") { repository.createFolder(parentId, name) }
    fun renameFolder(id: String, name: String) = action("Folder renamed.") { repository.renameFolder(id, name) }
    fun albumItems(albumId: String): Flow<List<AlbumItemEntity>> = collections.albumItems(albumId)
    fun createAlbum(name: String, items: List<AlbumItemEntity> = emptyList()) = action("Album created.") { collections.createAlbum(auth.value.accountId, name, items) }
    fun renameAlbum(albumId: String, name: String) = action("Album renamed.") { collections.renameAlbum(auth.value.accountId, albumId, name) }
    fun deleteAlbum(albumId: String) = action("Album deleted.") { collections.deleteAlbum(auth.value.accountId, albumId) }
    fun addItemsToAlbum(albumId: String, items: List<AlbumItemEntity>) = action {
        val result = collections.addItemsToAlbum(auth.value.accountId, albumId, items)
        message.value = when {
            result.added == 0 && result.duplicates > 0 -> "Those items are already in the album."
            result.duplicates > 0 -> "Added ${result.added} ${if (result.added == 1) "item" else "items"}. ${result.duplicates} already in the album were skipped."
            result.added == 1 -> "Added 1 item to the album."
            else -> "Added ${result.added} items to the album."
        }
    }
    fun moveToBin(items: List<BinnedMediaEntity>) = action {
        val result = collections.moveToBin(auth.value.accountId, destination.value?.id ?: 0L, items)
        message.value = when {
            result.moved == 0 -> "Those items are already in the Bin."
            result.duplicates > 0 -> "Moved ${result.moved} to the Bin. ${result.duplicates} were already there."
            result.moved == 1 -> "Moved 1 item to the Bin. It stays until you restore or permanently delete it."
            else -> "Moved ${result.moved} items to the Bin. They stay until you restore or permanently delete them."
        }
    }
    fun restoreFromBin(mediaKeys: List<String>) = action {
        val result = collections.restoreFromBin(auth.value.accountId, mediaKeys)
        val notes = buildList {
            if (result.missingLocal > 0) add("${result.missingLocal} no longer have a local file")
            if (result.missingCloud > 0) add("${result.missingCloud} no longer have a cloud record")
        }
        message.value = buildString {
            append("Restored ${result.restored} ${if (result.restored == 1) "item" else "items"} to your library.")
            if (notes.isNotEmpty()) append(" ${notes.joinToString("; ")}. Download or recover from Telegram if needed.")
        }
    }
    suspend fun planPermanentDelete(mediaKeys: List<String>) = collections.planPermanentDelete(auth.value.accountId, mediaKeys)
    fun finishPermanentDelete(result: PermanentDeleteResult, localActionConfirmed: Boolean) = action {
        if (!localActionConfirmed && result.localUris.isNotEmpty()) {
            message.value = "Android deletion was cancelled. Bin items were left unchanged."
            return@action
        }
        repository.finishPermanentDelete(auth.value.accountId, result)
        loadDevicePhotos()
        val cloudNote = when {
            result.preservedCloud > 0 && result.cloudFiles.isNotEmpty() -> "Deleted ${result.cloudFiles.size} Telegram ${if (result.cloudFiles.size == 1) "copy" else "copies"}; ${result.preservedCloud} shared Telegram ${if (result.preservedCloud == 1) "copy was" else "copies were"} kept."
            result.preservedCloud > 0 -> "${result.preservedCloud} shared Telegram ${if (result.preservedCloud == 1) "copy was" else "copies were"} kept."
            result.cloudFiles.isNotEmpty() -> "Deleted ${result.cloudFiles.size} Telegram ${if (result.cloudFiles.size == 1) "copy" else "copies"}."
            else -> "No Telegram copies needed deletion."
        }
        val localNote = if (Build.VERSION.SDK_INT < 30 && result.localUris.isNotEmpty()) " Local copies remain on this Android version." else ""
        message.value = "Permanently removed ${result.mediaKeys.size} ${if (result.mediaKeys.size == 1) "item" else "items"} from the Bin. $cloudNote$localNote"
    }
    fun downloadAll(files: List<CloudFileEntity>) = action {
        val queued = repository.queueDownloads(files)
        message.value = if (queued == 0) "Selected items are already downloaded and available on this device."
        else "$queued ${if (queued == 1) "download" else "downloads"} queued. Media will be saved to device storage."
    }
    fun removeItemsFromAlbum(albumId: String, mediaKeys: List<String>) = action("Removed from album.") { collections.removeItemsFromAlbum(auth.value.accountId, albumId, mediaKeys) }
    fun moveFile(file: CloudFileEntity, folderId: String?) = action("File moved without uploading it again.") { repository.moveFile(file, folderId) }
    fun renameFile(file: CloudFileEntity, name: String) = action("File renamed in cloud metadata.") { repository.renameFile(file, name) }
    fun moveFiles(files: List<CloudFileEntity>, folderId: String?) = action {
        require(files.isNotEmpty() && files.size <= 50) { "Choose up to 50 files at a time." }
        var completed = 0
        try { for (file in files) { repository.moveFile(file, folderId); completed++ }; message.value = "Moved $completed files." }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message.value = "Moved $completed of ${files.size} files. The operation stopped; sync your library before retrying unconfirmed moves." }
    }
    fun deleteFiles(files: List<CloudFileEntity>) = action {
        require(files.isNotEmpty() && files.size <= 50) { "Choose up to 50 files at a time." }
        var completed = 0
        try { for (file in files) { repository.delete(file); completed++ }; message.value = "Deleted $completed cloud files. Device originals were kept." }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message.value = "Deleted $completed of ${files.size} cloud files. The operation stopped; sync your library before retrying unconfirmed deletions. Device originals were kept." }
    }
    fun rebuild() = action("Library synced.") { repository.rebuildIndex() }
    fun export(file: CloudFileEntity, uri: Uri) = action("Verified copy saved to your chosen location.") { repository.export(file, uri) }
    suspend fun prepareShareUri(file: CloudFileEntity): Uri = repository.prepareShareUri(file)
    fun open(file: CloudFileEntity) = action { repository.open(file) }
    fun theme(value: String) = action { preferences.theme(value) }
    fun wifi(value: Boolean) = action { preferences.wifi(value) }
    fun charging(value: Boolean) = action { preferences.charging(value) }
    fun refreshCache() { viewModelScope.launch {
        cacheBytes.value = repository.cacheBytes()
    } }
    fun thumbnailWindow(files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) = photosThumbnails.window(files, visibleKeys)
    fun thumbnailWindow(consumer: String, files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) = photosThumbnails.window(consumer, files, visibleKeys)
    fun retryThumbnail(file: CloudFileEntity) = photosThumbnails.retry(file)
    fun clearCache() = action {
        photosThumbnails.cancelAndReset()
        repository.clearCache()
        cacheBytes.value = repository.cacheBytes()
    }
    fun releaseTelegramMediaCache() = action("Telegram cache check finished.") {
        repository.releaseTelegramMediaCache()
    }
    fun refreshMediaAccess() {
        mediaAccess.value = media.access()
    }

    fun loadDevicePhotos() {
        // Activity resume and the permission callback can arrive together. Keep one MediaStore
        // cursor traversal alive instead of launching duplicate scans of the same library.
        if (devicePhotosJob?.isActive == true) return
        if (!galleryIndexLoaded) mediaIndexState.value = MediaIndexState.LOADING
        mediaIndexRefreshing.value = true
        mediaIndexRefreshFailed.value = false
        devicePhotosJob = viewModelScope.launch {
            try {
                val access = media.access()
                val checkpoint = withContext(Dispatchers.IO) { media.generationCheckpoint() }
                val eventVersion = mediaChangeVersion.get()
                mediaAccess.value = access
                if (!GalleryIndexRefreshPolicy.shouldRefresh(galleryIndexLoaded, indexedMediaChangeVersion != eventVersion, galleryIndexAccess, access,
                        galleryIndexCheckpoint, checkpoint)) {
                    mediaIndexState.value = MediaIndexState.READY
                    return@launch
                }
                galleryReconciliationJobs.values.forEach(Job::cancel)
                galleryReconciliationJobs.clear()
                attemptedGalleryReconciliation.clear()
                galleryContentMatches.value = emptyMap()
                media.invalidateReconciliationHashes()
                val before = checkpoint
                try {
                    android.os.Trace.beginSection("TeleVault.MediaStore.index")
                    val refreshed = media.photos()
                    val after = withContext(Dispatchers.IO) { media.generationCheckpoint() }
                    devicePhotos.value = refreshed
                    galleryIndexLoaded = true
                    galleryIndexAccess = access
                    // A concurrent MediaStore mutation invalidates this snapshot; the next resume
                    // will traverse again instead of treating an inconsistent cursor as current.
                    galleryIndexCheckpoint = after?.takeIf { it == before }
                    indexedMediaChangeVersion = eventVersion.takeIf { mediaChangeVersion.get() == eventVersion }
                    mediaIndexState.value = MediaIndexState.READY
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    indexedMediaChangeVersion = null
                    mediaIndexRefreshFailed.value = true
                    mediaIndexState.value = if (galleryIndexLoaded) MediaIndexState.READY else MediaIndexState.FAILED
                    message.value = "Device media could not be read. Check photo access in Android Settings. The previous gallery index was kept."
                }
                finally { android.os.Trace.endSection() }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                indexedMediaChangeVersion = null
                mediaIndexRefreshFailed.value = true
                mediaIndexState.value = if (galleryIndexLoaded) MediaIndexState.READY else MediaIndexState.FAILED
                message.value = "Device media could not be read. Check photo access in Android Settings. The previous gallery index was kept."
            }
            finally { mediaIndexRefreshing.value = false }
        }
    }

    /** Free up space must wait for an in-flight resume refresh before trusting the gallery snapshot. */
    suspend fun refreshDevicePhotosForFreeUp(): Boolean {
        val accountId = auth.value.accountId
        val destinationId = destination.value?.id ?: 0L
        loadDevicePhotos()
        mediaIndexRefreshing.first { !it }
        // The first account-panel request can arrive before the cloud index collector has
        // emitted its initial value. Do not interpret that temporary empty snapshot as proof
        // that none of the selected device originals have verified cloud copies.
        combine(filesSnapshot, auth, destination) { snapshot, account, chat ->
            snapshot.loadedFor(accountId, destinationId) || account.accountId != accountId || (chat?.id ?: 0L) != destinationId
        }.first { it }
        if (auth.value.accountId != accountId || (destination.value?.id ?: 0L) != destinationId) return false
        return GalleryIndexRefreshPolicy.canStartFreeUpWorkflow(
            snapshotReady = mediaIndexState.value == MediaIndexState.READY,
            refreshing = mediaIndexRefreshing.value,
            lastRefreshFailed = mediaIndexRefreshFailed.value,
        )
    }

    suspend fun canOfferFreeUpSpace(photo: DevicePhoto?, cloud: CloudFileEntity?): Boolean {
        if (Build.VERSION.SDK_INT < 30 || photo == null || cloud == null || auth.value.step != AuthStep.READY ||
            mediaIndexRefreshFailed.value || !filesSnapshot.value.loadedFor(auth.value.accountId, destination.value?.id ?: 0L)) return false
        return try {
            media.current(photo.uri) == photo && repository.canOfferFreeUpSpace(photo, cloud)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    fun scanFreeUpSpace(cloudSnapshot: List<CloudFileEntity>, selectedItems: List<DevicePhoto>? = null): Long {
        freeSpaceJob?.cancel()
        val scanId = ++freeSpaceScanId
        freeSpace.value = FreeSpaceState(scanId = scanId, scanning = true)
        freeSpaceJob = viewModelScope.launch {
            try {
                val account = auth.value.accountId
                val chat = destination.value?.id ?: 0L
                check(account != 0L && chat != 0L && auth.value.step == AuthStep.READY) { "Connect Telegram and select your storage destination first." }
                val photos = if (selectedItems != null) withContext(Dispatchers.Default) { selectedItems.distinctBy { it.uri } }
                    else mutableListOf<DevicePhoto>().also { all -> media.scan(videos = true) { page -> all.addAll(page) } }
                if (Build.VERSION.SDK_INT < 30) {
                    freeSpace.value = FreeSpaceState(scanId = scanId, scanned = photos.size, total = photos.size, skipped = photos.size,
                        result = "Analysis complete. Android 10 and earlier do not support this feature's scoped deletion flow; no items are eligible for removal.")
                    return@launch
                }
                val cloudFilesByShape = withContext(Dispatchers.Default) {
                    cloudSnapshot.filter { it.accountId == account && it.chatId == chat &&
                        (it.mimeType.startsWith("image/") || it.mimeType.startsWith("video/")) }
                        .groupBy { it.size to it.mimeType }
                }
                val eligible = mutableListOf<FreeSpaceItem>()
                val reasons = linkedMapOf<FreeUpSpacePolicy.SkipReason, Int>()
                var processed = 0
                var lastPublishedCount = 0
                var lastPublishedAt = android.os.SystemClock.elapsedRealtime()
                fun publishProgress(force: Boolean = false) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (!force && processed - lastPublishedCount < 24 && now - lastPublishedAt < 200) return
                    freeSpace.value = freeSpace.value.copy(scanned = processed, total = photos.size,
                        eligible = eligible.toList(), skipped = reasons.values.sum(), skipReasons = reasons.toMap())
                    lastPublishedCount = processed
                    lastPublishedAt = now
                }
                fun skip(reason: FreeUpSpacePolicy.SkipReason) {
                    reasons[reason] = (reasons[reason] ?: 0) + 1
                    processed++
                    publishProgress()
                }
                fun readFailure(error: Exception) = if (error is SecurityException || error is java.io.IOException ||
                    (error is CloudOperationException && error.transient))
                    FreeUpSpacePolicy.SkipReason.PERMISSION_OR_NETWORK else FreeUpSpacePolicy.SkipReason.OTHER
                for (original in photos) {
                    currentCoroutineContext().ensureActive()
                    val current = try { media.current(original.uri) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { skip(readFailure(error)); continue }
                    if (current == null) { skip(FreeUpSpacePolicy.SkipReason.LOCAL_IDENTITY_UNAVAILABLE); continue }
                    if (current != original) { skip(FreeUpSpacePolicy.SkipReason.LOCAL_CHANGED); continue }
                    val associated = cloudFilesByShape[current.size to current.mimeType].orEmpty()
                    if (associated.isEmpty()) { skip(FreeUpSpacePolicy.SkipReason.CLOUD_RECORD_MISSING); continue }
                    val digest = try { media.sha256Fresh(current) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { skip(readFailure(error)); continue }
                    if (digest == null) { skip(FreeUpSpacePolicy.SkipReason.LOCAL_UNREADABLE); continue }
                    val match = FreeUpSpacePolicy.diagnoseCloudMatch(current, digest, account, chat, associated)
                    val cloud = match.file
                    if (cloud == null) { skip(requireNotNull(match.reason)); continue }
                    val reason = try { repository.diagnoseFreeUpSpace(current, digest, cloud) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { readFailure(error) }
                    if (reason != null) skip(reason)
                    else if (auth.value.accountId == account && destination.value?.id == chat) {
                        eligible += FreeSpaceItem(current, cloud, digest)
                        processed++
                        publishProgress()
                    }
                    else skip(FreeUpSpacePolicy.SkipReason.ACCOUNT_DESTINATION_MISMATCH)
                }
                android.util.Log.i("FreeUpSpace", "scan_complete scanned=${photos.size} eligible=${eligible.size} skip_reasons=${reasons.entries.joinToString(",") { "${it.key.name}:${it.value}" }}")
                freeSpace.value = freeSpace.value.copy(scanning = false, scanned = photos.size, total = photos.size,
                    eligible = eligible.toList(), skipped = reasons.values.sum(), skipReasons = reasons.toMap(),
                    selectedUris = eligible.mapTo(linkedSetOf()) { it.photo.uri }, result = "Analysis complete.")
            } catch (cancelled: CancellationException) {
                if (freeSpaceJob == coroutineContext[Job]) {
                    freeSpace.value = FreeSpaceState(scanId = scanId, result = "Scan cancelled. No files were changed.")
                }
                throw cancelled
            } catch (error: Exception) {
                if (freeSpaceJob == coroutineContext[Job]) {
                    freeSpace.value = FreeSpaceState(scanId = scanId, result = "Scan stopped safely: ${VaultRepository.friendlyError(error)}")
                }
            }
        }
        return scanId
    }

    fun cancelFreeUpScan() {
        freeSpaceJob?.cancel()
        freeSpaceJob = null
        if (freeSpace.value.scanning) freeSpace.value = freeSpace.value.copy(
            scanning = false, eligible = emptyList(), selectedUris = emptySet(),
            result = "Scan cancelled. No files were changed.",
        )
    }
    fun toggleFreeUpSelection(uri: String) {
        val current = freeSpace.value
        if (current.eligible.none { it.photo.uri == uri }) return
        val next = if (uri in current.selectedUris) current.selectedUris - uri else current.selectedUris + uri
        freeSpace.value = current.copy(selectedUris = next)
    }

    /** Revalidates identity, bytes, account, destination, Telegram message, and upload state. */
    suspend fun prepareFreeUpDeletion(): List<String> {
        val state = freeSpace.value
        // targetSdk 37 supports up to 2,000 URIs per MediaStore delete request.
        // Keep the remainder selected so the UI can continue with another consent batch.
        val selected = state.eligible.filter { it.photo.uri in state.selectedUris }.take(2_000)
        check(selected.isNotEmpty()) { "Select verified items to review." }
        val safe = mutableListOf<FreeSpaceItem>()
        var skipped = 0
        for (item in selected) {
            val current = media.current(item.photo.uri)
            if (current != item.photo || media.sha256Fresh(current ?: item.photo) != item.sha256 ||
                !repository.verifyFreeUpSpace(item.photo, item.sha256, item.cloud)) skipped++ else safe += item
        }
        val unsafeUris = selected.map { it.photo.uri }.toSet() - safe.map { it.photo.uri }.toSet()
        check(freeSpace.value == state) { "Selection changed. Review the items again." }
        freeSpace.value = state.copy(eligible = state.eligible.filterNot { it.photo.uri in unsafeUris },
            selectedUris = state.selectedUris - unsafeUris, skipped = state.skipped + skipped)
        check(safe.isNotEmpty()) { "Selected items changed or could not be reverified. They were left untouched; scan again." }
        savedStateHandle[FREE_SPACE_PENDING_URIS] = safe.map { it.photo.uri }
        savedStateHandle[FREE_SPACE_PENDING_SIZES] = safe.map { it.photo.size }
        return safe.map { it.photo.uri }
    }

    suspend fun finishFreeUpDeletion(systemApproved: Boolean) {
        val pendingUris: List<String> = savedStateHandle[FREE_SPACE_PENDING_URIS] ?: emptyList()
        val pendingSizes: List<Long> = savedStateHandle[FREE_SPACE_PENDING_SIZES] ?: emptyList()
        savedStateHandle.remove<List<String>>(FREE_SPACE_PENDING_URIS)
        savedStateHandle.remove<List<Long>>(FREE_SPACE_PENDING_SIZES)
        if (!systemApproved) {
            FreeUpSpacePolicy.deletionSummary(false, pendingUris, pendingSizes, emptyMap())
            freeSpace.value = freeSpace.value.copy(result = "Android deletion was cancelled. No removal was counted as successful.")
            return
        }
        val existence = mutableMapOf<String, Boolean?>()
        for ((index, uri) in pendingUris.withIndex()) {
            try {
                val remaining = media.current(uri)
                existence[uri] = remaining != null
            } catch (_: SecurityException) { existence[uri] = null }
            catch (_: Exception) { existence[uri] = null }
        }
        val summary = FreeUpSpacePolicy.deletionSummary(true, pendingUris, pendingSizes, existence)
        loadDevicePhotos()
        freeSpace.value = freeSpace.value.copy(result = "${summary.removed} removed (estimated ${humanSize(summary.estimatedBytes)}); ${summary.failed} failed; ${summary.uncertain} uncertain. Re-scan to refresh eligibility.",
            selectedUris = freeSpace.value.selectedUris - pendingUris.toSet(),
            eligible = freeSpace.value.eligible.filterNot { item -> item.photo.uri in existence })
    }

    /** Hash only visible gallery candidates on IO and only within the active account/destination. */
    fun reconcileGalleryWindow(local: List<DevicePhoto>, cloudOnly: List<CloudFileEntity>, cloudFiles: List<CloudFileEntity>,
        account: Long, chat: Long) {
        if (account == 0L || account != auth.value.accountId || chat != (destination.value?.id ?: 0L)) return
        val scope = account to chat
        if (galleryReconciliationScope != scope) {
            galleryReconciliationJobs.values.forEach(Job::cancel)
            galleryReconciliationJobs.clear()
            attemptedGalleryReconciliation.clear()
            galleryContentMatches.value = emptyMap()
            galleryReconciliationScope = scope
        }
        val localRequests = local.distinctBy { it.uri }.take(20)
        val cloudRequests = cloudOnly.distinctBy { it.key }.take(20)
        val workBudget = GalleryReconciliationBudget()
        val desired = (localRequests.map { "local:${it.uri}" } + cloudRequests.map { "cloud:${it.key}" }).toSet()
        (galleryReconciliationJobs.keys - desired).toList().forEach { key ->
            galleryReconciliationJobs.remove(key)?.cancel()
            attemptedGalleryReconciliation.remove(key)
        }
        localRequests.forEach { photo ->
            val requestKey = "local:${photo.uri}"
            if (requestKey in attemptedGalleryReconciliation || requestKey in galleryReconciliationJobs) return@forEach
            attemptedGalleryReconciliation += requestKey
            galleryReconciliationJobs[requestKey] = viewModelScope.launch {
                try {
                    galleryReconciliationSemaphore.withPermit {
                        val digest = media.sha256(photo, workBudget) ?: return@withPermit
                        val match = withContext(Dispatchers.Default) {
                            GalleryReconciliation.cloudForVerifiedContent(photo, digest, account, chat, cloudFiles)
                        }
                        if (match != null && galleryReconciliationScope == scope && auth.value.accountId == account &&
                            (destination.value?.id ?: 0L) == chat) {
                            galleryContentMatches.value = galleryContentMatches.value + (match.key to photo)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    attemptedGalleryReconciliation.remove(requestKey)
                } finally { if (galleryReconciliationJobs[requestKey] == coroutineContext[Job]) galleryReconciliationJobs.remove(requestKey) }
            }
        }
        cloudRequests.forEach { file ->
            val requestKey = "cloud:${file.key}"
            if (requestKey in attemptedGalleryReconciliation || requestKey in galleryReconciliationJobs) return@forEach
            attemptedGalleryReconciliation += requestKey
            galleryReconciliationJobs[requestKey] = viewModelScope.launch {
                try {
                    galleryReconciliationSemaphore.withPermit {
                        if (file.accountId != account || file.chatId != chat) return@withPermit
                        val match = media.findLocalContentMatch(file, workBudget)
                        if (match != null && galleryReconciliationScope == scope && auth.value.accountId == account &&
                            (destination.value?.id ?: 0L) == chat) {
                            galleryContentMatches.value = galleryContentMatches.value + (file.key to match)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    attemptedGalleryReconciliation.remove(requestKey)
                } finally { if (galleryReconciliationJobs[requestKey] == coroutineContext[Job]) galleryReconciliationJobs.remove(requestKey) }
            }
        }
        while (attemptedGalleryReconciliation.size > 1_000) attemptedGalleryReconciliation.remove(attemptedGalleryReconciliation.first())
    }
    fun previewBackup(videos: Boolean, albums: Set<String>) = action { backupPreview.value = backup.preview(videos, albums) }
    fun enableBackup() = action("Automatic backup enabled. Android will schedule eligible files under your chosen constraints.") {
        backup.enable(requireNotNull(backupPreview.value)); backupPreview.value = null
    }
    fun enableExistingBackup() = action("Automatic backup enabled.") { backup.enableExisting() }
    fun disableBackup() = action { backup.disable() }
    fun setDeviceAlbumBackup(album: String, enabled: Boolean) = action(if (enabled) "Folder backup enabled." else "Folder backup disabled.") {
        backup.setAlbumBackup(album, enabled)
    }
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
        val generation = ++viewerGeneration
        viewerJob?.cancel()
        viewing.value = MediaViewState(key = file.key, total = file.size, phase = MediaViewPhase.PREPARING)
        viewerJob = viewModelScope.launch {
            try {
                repository.viewMedia(file,
                    progress = { bytes -> viewing.update { state ->
                        if (viewerGeneration == generation) state.copy(bytes = bytes, phase = MediaViewPhase.DOWNLOADING) else state
                    } },
                    verifying = { viewing.update { state ->
                        if (viewerGeneration == generation) state.copy(phase = MediaViewPhase.VERIFYING) else state
                    } }) {
                    if (viewerGeneration != generation) return@viewMedia
                    viewing.update { state ->
                        if (viewerGeneration == generation) MediaViewState(file.key, it.path, bytes = file.size, total = file.size, phase = MediaViewPhase.READY) else state
                    }
                    awaitCancellation()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                viewing.update { state -> if (viewerGeneration == generation)
                    MediaViewState(file.key, error = VaultRepository.friendlyError(error), total = file.size) else state }
            }
        }
    }
    fun cancelMedia() { viewerGeneration++; viewerJob?.cancel(); viewing.value = viewing.value.copy(error = "Download cancelled. Retry when ready.", phase = MediaViewPhase.PREPARING) }
    fun closeMedia() { viewerGeneration++; viewerJob?.cancel(); viewerJob = null; viewing.value = MediaViewState() }

    override fun onCleared() {
        mediaChangeRegistration?.close()
        mediaChangeRegistration = null
        super.onCleared()
    }

    private companion object {
        const val FREE_SPACE_PENDING_URIS = "free_space_pending_uris"
        const val FREE_SPACE_PENDING_SIZES = "free_space_pending_sizes"
    }
}

enum class MediaViewPhase { PREPARING, DOWNLOADING, VERIFYING, READY }

data class MediaViewState(
    val key: String = "", val path: String? = null, val error: String? = null,
    val bytes: Long = 0, val total: Long = 0, val phase: MediaViewPhase = MediaViewPhase.PREPARING,
)

internal fun CloudFileEntity.resolvedMimeType(): String {
    val cleanMime = mimeType.trim().lowercase()
    if (cleanMime.isNotBlank() && cleanMime != "application/octet-stream") {
        return cleanMime
    }
    val ext = name.substringAfterLast('.', "").trim().lowercase()
    return when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic", "heif" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "3gp", "3gpp" -> "video/3gpp"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "amr" -> "audio/amr"
        else -> runCatching { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.lowercase() }.getOrNull() ?: cleanMime
    }
}

internal fun CloudFileEntity.isVideo(): Boolean =
    resolvedMimeType().startsWith("video/")

internal fun CloudFileEntity.isImage(): Boolean =
    resolvedMimeType().startsWith("image/")

internal fun CloudFileEntity.isAudio(): Boolean =
    resolvedMimeType().startsWith("audio/")

internal fun CloudFileEntity.supportsInAppMediaViewer(): Boolean {
    val mime = resolvedMimeType()
    return mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
}

/** Viewer rendering ignores byte ticks while preserving verification and errors. */
internal fun MediaViewState.forViewer(): MediaViewState = copy(bytes = 0, total = 0)

internal fun MediaViewState.readyPathFor(expectedKey: String?): String? =
    path?.takeIf { it.isNotBlank() && expectedKey != null && key == expectedKey && phase == MediaViewPhase.READY && error == null }
