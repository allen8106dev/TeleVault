package com.allen.televault.data.repository

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.work.*
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.*
import com.allen.televault.domain.model.*
import com.allen.televault.domain.usecase.DiscoverBackupMedia
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class BackupPreview(val count: Int, val albums: Map<String, Int>, val limited: Boolean,
    val account: Long, val chat: Long, val videos: Boolean, val selectedAlbums: Set<String>)

@Singleton
class BackupRepository @Inject constructor(
    @param:ApplicationContext private val context: Context, private val vault: VaultRepository,
    private val dao: VaultDao, private val media: DeviceMediaRepository, private val preferences: VaultPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val work get() = WorkManager.getInstance(context)
    private var started = false
    val throughput = MutableStateFlow(BackupSpeedStats())
    val settings = preferences.backup
    fun counts(account: Long, chat: Long) = dao.observeBackupCounts(account, chat)
    fun candidates(account: Long, chat: Long) = dao.observeCandidates(account, chat)
    fun ambiguousTransfers(account: Long, chat: Long) = dao.observeAmbiguousBackupTransfers(account, chat)
    fun activity(account: Long, chat: Long) = dao.observeMetadata("backup_activity_$account:$chat").map { it?.value ?: "No automatic backup scan yet" }
    fun indexStatus(account: Long, chat: Long) = dao.observeMetadata("last_index_$account:$chat").map { it?.value?.toLongOrNull() }
    fun cooldown(account: Long) = dao.observeMetadata("cooldown_$account").map { it?.value }.distinctUntilChanged()
    fun cooldownRemainingMillis(raw: String?): Long? {
        if (raw == null || raw == "unknown") return null
        val deadline = BackupCooldown.deadline(raw) ?: return null
        return BackupCooldown.remainingMillis(deadline, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount())
    }

    /** Rechecks only the existing per-account Room cooldown; no Telegram request is made. */
    suspend fun refreshCooldown(account: Long) {
        if (account == 0L) return
        val key = "cooldown_$account"
        val raw = dao.metadata(key)?.value ?: return
        if (raw == "unknown") return // Keep the no-deadline FloodWait marker for the existing worker path.
        val deadline = BackupCooldown.deadline(raw)
        if (deadline == null) {
            dao.deleteMetadataIfUnchanged(key, raw)
            return
        }
        val wallNow = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()
        val boot = bootCount()
        val rebased = BackupCooldown.rebaseAfterReboot(deadline, wallNow, elapsedNow, boot)
        if (rebased != null) {
            dao.replaceMetadataIfUnchanged(key, raw, rebased)
            return
        }
        if (BackupCooldown.remainingMillis(deadline, wallNow, elapsedNow, boot) <= 0L)
            dao.deleteMetadataIfUnchanged(key, raw)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        if (started) return
        started = true
        scope.launch {
            var previous: Pair<BackupPreferences, Preferences>? = null
            combine(settings, preferences.values, vault.provider.auth) { backup, prefs, auth -> Triple(backup, prefs, auth) }
                .distinctUntilChanged().collect { (backup, prefs, auth) ->
                    try {
                        if (auth.step == AuthStep.READY && auth.accountId != 0L) vault.recoverQueuedTransfers(auth.accountId)
                        if (!backup.enabled || backup.paused || (auth.step !in setOf(AuthStep.STARTING, AuthStep.READY)) ||
                            (auth.step == AuthStep.READY && auth.accountId != backup.account)) {
                            work.cancelAllWorkByTag(TAG)
                        } else if (auth.step == AuthStep.READY) {
                            val periodic = PeriodicWorkRequestBuilder<BackupWorker>(15, TimeUnit.MINUTES)
                                .setInputData(workDataOf("account" to backup.account, "chat" to backup.chat))
                                .setConstraints(constraints(prefs)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                                .addTag(TAG).build()
                            work.enqueueUniquePeriodicWork("backup-periodic", ExistingPeriodicWorkPolicy.UPDATE, periodic)
                            val policy = if (previous != null && previous != (backup to prefs)) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
                            val wait = cooldownDelay(backup.account)
                            enqueue(backup, prefs, if (wait != null) ExistingWorkPolicy.REPLACE else policy, wait ?: 0)
                        }
                        previous = backup to prefs
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { status(backup, VaultRepository.friendlyError(error)) }
                }
        }
        scope.launch {
            combine(settings, preferences.values, vault.provider.auth) { backup, prefs, auth -> Triple(backup, prefs, auth) }
                .flatMapLatest { (backup, prefs, auth) -> cooldown(backup.account).map { Triple(backup, prefs, auth) to it } }
                .collect { (state, raw) ->
                    val (backup, prefs, auth) = state
                    try {
                        if (auth.step != AuthStep.READY || auth.accountId != backup.account || !backup.enabled || backup.paused) return@collect
                        val deadline = BackupCooldown.deadline(raw) ?: return@collect
                        val rebase = BackupCooldown.rebaseAfterReboot(deadline, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount())
                        if (rebase != null) {
                            dao.metadata(AppMetadataEntity("cooldown_${backup.account}", rebase))
                            return@collect
                        }
                        val wait = BackupCooldown.remainingMillis(deadline, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount())
                        BackupCooldown.resumeDelayMillis(wait)?.let { enqueue(backup, prefs, ExistingWorkPolicy.REPLACE, it) }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* The regular WorkManager schedule remains the fallback. */ }
                }
        }
    }

    private fun constraints(prefs: Preferences) = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(prefs.chargingOnly).setRequiresStorageNotLow(true).build()

    private fun enqueue(backup: BackupPreferences, prefs: Preferences, policy: ExistingWorkPolicy, delayMillis: Long = 0) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInputData(workDataOf("account" to backup.account, "chat" to backup.chat))
            .setConstraints(constraints(prefs)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInitialDelay(delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .addTag(TAG).build()
        work.enqueueUniqueWork("backup-now", policy, request)
    }

    private suspend fun cooldownDelay(account: Long): Long? {
        val raw = dao.metadata("cooldown_$account")?.value ?: return null
        val deadline = BackupCooldown.deadline(raw) ?: return null
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = bootCount()
        val rebased = BackupCooldown.rebaseAfterReboot(deadline, nowWall, nowElapsed, boot)
        if (rebased != null) dao.metadata(AppMetadataEntity("cooldown_$account", rebased))
        return BackupCooldown.resumeDelayMillis(BackupCooldown.remainingMillis(deadline, nowWall, nowElapsed, boot))
    }

    suspend fun hasKnownCooldown(account: Long): Boolean = cooldownDelay(account) != null

    private fun bootCount(): Int = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)

    suspend fun preview(videos: Boolean, albums: Set<String>): BackupPreview {
        val account = vault.provider.currentAccountId()
        val chat = requireNotNull(vault.destination.value) { "Choose your private storage first." }.id
        check(dao.metadata("last_index_$account:$chat") != null) { "Rebuild the cloud index before enabling backup, so existing files can be reconciled." }
        var count = 0
        val available = mutableMapOf<String, Int>()
        media.scan(videos) { page -> page.forEach {
            if (BackupPolicy.eligible(it, videos, emptySet())) available[it.album] = (available[it.album] ?: 0) + 1
            if (BackupPolicy.eligible(it, videos, albums)) count++
        } }
        return BackupPreview(count, available.toSortedMap(), !media.access().full(videos), account, chat, videos, albums)
    }

    suspend fun enable(preview: BackupPreview) {
        check(vault.provider.currentAccountId() == preview.account && vault.destination.value?.id == preview.chat) { "Storage changed. Review the initial backup again." }
        check(dao.metadata("last_index_${preview.account}:${preview.chat}") != null)
        dao.metadata(AppMetadataEntity("backup_scan_${preview.account}:${preview.chat}", "0"))
        preferences.backup(BackupPreferences(true, false, preview.videos, preview.selectedAlbums, preview.account, preview.chat))
    }
    suspend fun enableExisting() {
        val backup = settings.first()
        val account = vault.provider.currentAccountId()
        val chat = vault.destination.value?.id ?: 0L
        check(backup.account == account && backup.chat == chat && account != 0L && chat != 0L) { "Backup needs initial setup." }
        check(dao.metadata("last_index_${account}:${chat}") != null) { "Complete cloud recovery before enabling backup." }
        preferences.backup(backup.copy(enabled = true, paused = false))
        enqueue(backup.copy(enabled = true, paused = false), preferences.values.first(), ExistingWorkPolicy.KEEP)
    }
    suspend fun disable() { preferences.backup(settings.first().copy(enabled = false)); work.cancelAllWorkByTag(TAG) }
    suspend fun setAlbumBackup(album: String, enabled: Boolean) = mutex.withLock {
        val account = vault.provider.currentAccountId()
        val chat = requireNotNull(vault.destination.value) { "Choose private storage before enabling backup." }.id
        val old = settings.first()
        val videos = if (old.account == account && old.chat == chat) old.videos else false
        val reviewed = preview(videos, emptySet())
        check(reviewed.account == account && reviewed.chat == chat &&
            vault.provider.currentAccountId() == account && vault.destination.value?.id == chat) { "Storage changed. Try again." }
        check(settings.first() == old) { "Backup settings changed. Try again." }
        check(dao.metadata("last_index_$account:$chat") != null) { "Complete cloud recovery before enabling backup." }
        val next = BackupAlbumSelection.change(old, account, chat, reviewed.albums.keys, album, enabled)
        dao.metadata(AppMetadataEntity("backup_scan_$account:$chat", "0"))
        preferences.backup(next)
        // Empty means "all folders" to the scanner, so the last folder explicitly disables backup.
        if (!next.enabled) work.cancelAllWorkByTag(TAG)
    }
    suspend fun pause(paused: Boolean) { preferences.backup(settings.first().copy(paused = paused)); if (paused) work.cancelAllWorkByTag(TAG) }
    suspend fun now() {
        val backup = settings.first()
        requireActive(backup)
        enqueue(backup, preferences.values.first(), ExistingWorkPolicy.KEEP)
    }
    suspend fun retryFailed() = mutex.withLock {
        val backup = settings.first(); requireActive(backup)
        vault.reconcileBackup(backup.account, backup.chat)
        dao.backupPending(backup.account, backup.chat).filter { it.state == "FAILED" && it.pendingMessageId == null }.forEach { dao.state(it.id, "QUEUED") }
        enqueue(backup, preferences.values.first(), ExistingWorkPolicy.KEEP)
    }
    suspend fun retryAmbiguousAfterConfirmedAbsence(id: String, expectedMessageId: Long) = mutex.withLock {
        val backup = settings.first(); requireActive(backup)
        check(dao.metadata("last_index_${backup.account}:${backup.chat}") != null) { "Complete cloud recovery before retrying this backup." }
        val transfer = requireNotNull(dao.transfer(id))
        check(transfer.accountId == backup.account && transfer.chatId == backup.chat) { "This item belongs to another account or storage destination." }
        vault.retryAmbiguousBackupAfterConfirmedAbsence(id, expectedMessageId)
    }
    private suspend fun requireActive(expected: BackupPreferences) {
        val current = settings.first()
        check(current == expected && current.enabled && !current.paused) { "Automatic backup is disabled, paused, or its selection changed." }
        check(vault.provider.currentAccountId() == current.account && preferences.destination(current.account) == current.chat) { "Backup is suspended because the account or storage destination changed." }
        check(media.access().any) { "Photo library access was revoked. Grant access in Settings; individual picker uploads remain available." }
        val cooldownRaw = dao.metadata("cooldown_${current.account}")?.value
        val deadline = BackupCooldown.deadline(cooldownRaw)
        if (deadline != null) {
            val nowWall = System.currentTimeMillis(); val nowElapsed = SystemClock.elapsedRealtime(); val boot = bootCount()
            BackupCooldown.rebaseAfterReboot(deadline, nowWall, nowElapsed, boot)?.let {
                dao.metadata(AppMetadataEntity("cooldown_${current.account}", it))
            }
            check(BackupCooldown.remainingMillis(deadline, nowWall, nowElapsed, boot) == 0L) {
                "Telegram requested a wait. Backup will resume when the cooldown expires."
            }
        }
    }
    private suspend fun status(backup: BackupPreferences, text: String) {
        dao.metadata(AppMetadataEntity("backup_activity_${backup.account}:${backup.chat}", text))
    }
    suspend fun runBatch(account: Long, chat: Long, foreground: suspend (String) -> Unit): Boolean = mutex.withLock {
        val backup = settings.first()
        if (backup.account != account || backup.chat != chat || !backup.enabled || backup.paused) return@withLock false
        try {
            withTimeout(45_000) { vault.provider.auth.first { it.step != AuthStep.STARTING && (it.step != AuthStep.READY || it.accountId != 0L) } }
            requireActive(backup)
            check(dao.metadata("last_index_$account:$chat") != null) { "Complete cloud recovery before automatic backup." }
            vault.provider.verifyDestination(chat)
            vault.reconcileBackup(account, chat)
            dao.backupPending(account, chat).filter { it.state == "FAILED" && it.pendingMessageId == null }.forEach {
                val retryAt = dao.metadata("retry_${it.id}")?.value?.toLongOrNull() ?: 0
                val attempts = dao.metadata("attempts_${it.id}")?.value?.toIntOrNull() ?: 0
                if (retryAt > 0 && System.currentTimeMillis() >= retryAt && attempts <= 3) {
                    dao.state(it.id, "QUEUED")
                    dao.metadata(AppMetadataEntity("retry_${it.id}", "0"))
                }
            }
            status(backup, "Discovering accessible photos${if (backup.videos) " and videos" else ""}")
            val scanKey = "backup_scan_$account:$chat"
            val fullKey = "backup_full_$account:$chat"
            val generationKey = "backup_media_generation_$account:$chat"
            val mediaVersionKey = "backup_media_version_$account:$chat"
            val now = System.currentTimeMillis()
            val last = dao.metadata(scanKey)?.value?.toLongOrNull() ?: 0
            val full = dao.metadata(fullKey)?.value?.toLongOrNull() ?: 0
            val accessKey = "backup_access_$account:$chat"
            val access = media.access().toString()
            val generationSnapshot = media.generationCheckpoint()
            val storedGeneration = dao.metadata(generationKey)?.value?.toLongOrNull()
            val storedVersion = dao.metadata(mediaVersionKey)?.value
            val generationInvalid = generationSnapshot != null &&
                (storedGeneration == null || storedGeneration < 0 || storedVersion != generationSnapshot.version || storedGeneration > generationSnapshot.generation)
            val generationUnavailable = media.generationSupported && generationSnapshot == null
            val selectionKey = "backup_selection_$account:$chat"
            val selection = "videos=${backup.videos};albums=${backup.albums.sorted().joinToString("|")}"
            val fullScan = now - full > 86_400_000 || dao.metadata(accessKey)?.value != access ||
                dao.metadata(selectionKey)?.value != selection || generationInvalid || generationUnavailable
            val generationRange = if (!fullScan && generationSnapshot != null && storedGeneration != null &&
                storedGeneration <= generationSnapshot.generation) {
                if (storedGeneration < generationSnapshot.generation) (storedGeneration + 1)..generationSnapshot.generation else 1L..0L
            } else null
            val discoveryStarted = SystemClock.elapsedRealtime()
            val discovery = DiscoverBackupMedia().run(account, chat, backup.videos, backup.albums, scan = { page ->
                media.scan(backup.videos, if (fullScan) 0 else (last - 60_000).coerceAtLeast(0), generationRange, page = page)
            }, persist = { id, photo ->
                requireActive(backup)
                dao.discover(BackupCandidateEntity(id, account, chat, photo.uri, photo.size, photo.modifiedAt, photo.generationModified),
                        TransferEntity(id, account, chat, "UPLOAD", name = VaultRepository.safeName(photo.name), sourceUri = photo.uri,
                            mimeType = photo.mimeType, totalBytes = photo.size, originalCreatedAt = photo.createdAt))
            }, checkpoint = {
                requireActive(backup)
                dao.metadata(AppMetadataEntity(scanKey, now.toString()))
                if (fullScan) dao.metadata(AppMetadataEntity(fullKey, now.toString()))
                dao.metadata(AppMetadataEntity(accessKey, access))
                dao.metadata(AppMetadataEntity(selectionKey, selection))
                if (generationSnapshot != null) {
                    dao.metadata(AppMetadataEntity(generationKey, generationSnapshot.generation.toString()))
                    dao.metadata(AppMetadataEntity(mediaVersionKey, generationSnapshot.version))
                } else {
                    dao.deleteMetadata(generationKey)
                    dao.deleteMetadata(mediaVersionKey)
                }
            })
            status(backup, "Discovery: ${discovery.scanned} changed items, ${discovery.added} queued, ${discovery.eligible - discovery.added} already known; ${SystemClock.elapsedRealtime() - discoveryStarted} ms. Telegram requests during discovery: 0.")
            // One worker drains a bounded batch through the sole transfer engine.
            val queued = dao.backupPending(account, chat).filter { it.state == "QUEUED" }
                .map { BackupQueueItem(it.id, it.totalBytes, it.createdAt, it.mimeType.startsWith("video/")) }
                .let { BackupQueueScheduling.order(it, System.currentTimeMillis()) }.take(10)
            val tracker = BackupThroughput()
            throughput.value = tracker.snapshot()
            for ((index, transfer) in queued.withIndex()) {
                requireActive(backup)
                // Drain explicitly user-selected uploads before beginning another background item.
                if (dao.hasQueuedUserUpload(account)) break
                foreground("Backing up item ${index + 1} of ${queued.size}")
                val selected = requireNotNull(dao.transfer(transfer.id))
                status(backup, "Backing up ${selected.name}")
                if (!vault.executeTransfer(transfer.id, beforeUpload = { requireActive(backup) }, onUploadProgress = { bytes ->
                    throughput.value = tracker.progress(tracker.snapshot().uploadedBytes + bytes)
                }, onUploadConfirmed = { bytes -> throughput.value = tracker.completed(bytes) })) {
                    status(backup, "An upload needs attention. Open Transfers to retry or reconcile it.")
                    // Stop the batch on any error, including rate limits. No rapid follow-up sends.
                    return@withLock false
                }
            }
            val more = dao.backupPending(account, chat).any { it.state == "QUEUED" }
            status(backup, if (more) "Waiting for the next backup batch" else "Scan finished. Counts cover discovered accessible media; review any failures below.")
            if (more) enqueue(backup, preferences.values.first(), ExistingWorkPolicy.APPEND_OR_REPLACE)
            if (dao.metadata("cooldown_$account")?.value == "unknown") dao.deleteMetadata("cooldown_$account")
            more
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { status(backup, "Backup stopped or interrupted. Pending items will be checked before sending again.") }
            throw cancelled
        } catch (error: Exception) {
            (error as? CloudOperationException)?.takeIf { it.rateLimited }?.let { limited ->
                val value = limited.retryAfterSeconds?.let {
                    BackupCooldown.extend(dao.metadata("cooldown_$account")?.value, it,
                        System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount())
                } ?: "unknown"
                dao.metadata(AppMetadataEntity("cooldown_$account", value))
            }
            if ((error as? CloudOperationException)?.rateLimited != true && dao.metadata("cooldown_$account")?.value == "unknown")
                dao.deleteMetadata("cooldown_$account")
            status(backup, VaultRepository.friendlyError(error))
            throw error
        }
    }
    companion object { const val TAG = "televault-backup" }
}
