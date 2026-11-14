package com.allen.televault.data.people

import android.content.Context
import androidx.work.*
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.domain.model.AuthStep
import com.allen.televault.domain.model.DevicePhoto
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Scoped recognition jobs never enqueue uploads or change photo permissions. */
@Singleton
class PeopleAutomation @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val people: PeopleRepository, private val vault: VaultRepository,
    private val database: VaultDatabase, private val media: DeviceMediaRepository,
    private val preferences: VaultPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val work get() = WorkManager.getInstance(context)
    private var started = false
    private var observer: AutoCloseable? = null
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private fun name(account: Long, chat: Long) = "people-$account-$chat"

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        observer = runCatching { media.observeChanges { changes.tryEmit(Unit) } }.getOrNull()
        scope.launch {
            while (isActive) {
                try {
            combine(vault.provider.auth, vault.destination, preferences.values) { auth, destination, prefs -> Triple(auth, destination, prefs) }
                .filter { it.first.step != AuthStep.STARTING }
                .flatMapLatest { (auth, destination, prefs) ->
                    val chat = destination?.id ?: if (auth.accountId != 0L) preferences.destination(auth.accountId) else 0L
                    database.dao().observeMetadataPrefix("people_").map { rows ->
                        val enabled = rows.any { it.key == "people_enabled_${auth.accountId}_$chat" && it.value == "1" }
                        val paused = rows.any { it.key == "people_paused_${auth.accountId}_$chat" && it.value == "1" }
                        Schedule(auth.accountId, chat, auth.step == AuthStep.READY && enabled && !paused, prefs.wifiOnly, prefs.chargingOnly,
                            rows.any { it.key == "people_cloud_${auth.accountId}_$chat" && it.value == "1" })
                    }.distinctUntilChanged()
                }.distinctUntilChanged().collectLatest { state ->
                    // Only one account/destination schedule may be active. Durable worker guards also recheck it.
                    val scopeTag = "people-scope-${state.account}-${state.chat}"
                    val policyTag = "people-policy-${state.wifi}-${state.charging}-${state.cloud}"
                    for (info in work.getWorkInfosByTag(TAG).get().filterNot { it.state.isFinished }) {
                        if (!state.enabled || scopeTag !in info.tags || policyTag !in info.tags) work.cancelWorkById(info.id).result.awaitCompletion()
                    }
                    if (!state.enabled || state.account == 0L || state.chat == 0L) return@collectLatest
                    val constraints = Constraints.Builder().setRequiredNetworkType(if (state.wifi) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .setRequiresCharging(state.charging).setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()
                    val input = workDataOf("account" to state.account, "chat" to state.chat)
                    work.enqueueUniquePeriodicWork(name(state.account, state.chat) + "-periodic", ExistingPeriodicWorkPolicy.UPDATE,
                        PeriodicWorkRequestBuilder<PeopleWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).setInputData(input).addTag(TAG).addTag(scopeTag).addTag(policyTag).build())
                    merge(changes.onStart { emit(Unit) }, database.dao().observeFiles(state.account, state.chat)
                        .map { files -> files.map { it.key to it.sha256 } }.distinctUntilChanged().map { Unit })
                        .debounce(2_000).collect {
                            work.enqueueUniqueWork(name(state.account, state.chat), ExistingWorkPolicy.KEEP,
                                OneTimeWorkRequestBuilder<PeopleWorker>().setConstraints(constraints).setInputData(input)
                                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).addTag(TAG).addTag(scopeTag).addTag(policyTag).build())
                        }
                }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { delay(30_000) } // Retry transient scheduler failures without losing the durable schedule.
            }
        }
    }

    suspend fun enable(account: Long, chat: Long, cloud: Boolean) = people.configure(account, chat, cloud)
    suspend fun pause(account: Long, chat: Long, paused: Boolean) {
        people.pause(account, chat, paused)
        if (paused) work.cancelAllWorkByTag(TAG).result.awaitCompletion()
    }
    suspend fun forget(account: Long, chat: Long) {
        pause(account, chat, true)
        people.forget(account, chat)
    }

    suspend fun runBatch(account: Long, chat: Long): Boolean = withContext(Dispatchers.IO) {
        val auth = withTimeoutOrNull(30_000) { vault.provider.auth.first { it.step != AuthStep.STARTING } } ?: return@withContext true
        if (auth.step != AuthStep.READY || auth.accountId != account || preferences.destination(account) != chat || !people.active(account, chat)) return@withContext false
        vault.preparePeopleDestination(account, chat)
        fun current() = vault.provider.auth.value.accountId == account && vault.provider.auth.value.step == AuthStep.READY && vault.destination.value?.id == chat
        if (!current()) return@withContext false
        // Destination validation and recovery are prerequisites, even when local files are available.
        if (database.dao().metadata("last_index_$account:$chat") == null) {
            people.progress.value = PeopleProgress(account, chat, stage = "Waiting for cloud library recovery before automatic analysis.")
            return@withContext false
        }
        val binned = database.dao().binnedMedia(account)
        val hidden = binned.flatMap { listOfNotNull(it.mediaKey, it.deviceUri, it.cloudKey) }.toSet()
        val photos = mutableListOf<DevicePhoto>()
        if (media.access().images || media.access().selected) media.scan(false) { page -> photos += page.filter { it.uri !in hidden } }
        val files = database.dao().observeFiles(account, chat).first().filter { it.key !in hidden && it.mimeType.startsWith("image/") && it.sha256?.matches(Regex("[a-f0-9]{64}")) == true }
        val cloud = database.dao().metadata("people_cloud_${account}_$chat")?.value == "1"
        val localByUri = photos.associateBy { it.uri }
        val uploaded = database.dao().completedPeopleUploads(account, chat).groupBy { it.transfer.cloudKey }
        val linked = mutableSetOf<String>()
        val sources = mutableListOf<PeoplePhotoSource>()
        for (file in files) {
            currentCoroutineContext().ensureActive()
            val evidence = uploaded[file.key]?.firstOrNull()
            val local = evidence?.transfer?.sourceUri?.let(localByUri::get)?.takeIf {
                it.size == file.size && evidence.candidateSize == it.size && evidence.candidateModifiedAt == it.modifiedAt &&
                    evidence.candidateGeneration == it.generationModified
            }
            if (local != null) linked += local.uri
            if (local != null || cloud) sources += PeoplePhotoSource(local, file)
        }
        sources += photos.filter { it.uri !in linked }.map { PeoplePhotoSource(it, null) }
        check(current() && preferences.destination(account) == chat)
        // Leave headroom under WorkManager's normal execution deadline. Commits are per complete image.
        withTimeoutOrNull(7 * 60_000L) {
            val morePhotos = people.scan(account, chat, sources, ::current)
            val moreGroups = people.consolidate(account, chat, ::current)
            morePhotos || moreGroups
        } ?: true
    }

    private data class Schedule(val account: Long, val chat: Long, val enabled: Boolean, val wifi: Boolean, val charging: Boolean, val cloud: Boolean)
    companion object { const val TAG = "people-analysis" }
}

private suspend fun java.util.concurrent.Future<*>.awaitCompletion() = withContext(Dispatchers.IO) { get(); Unit }

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PeopleDependencies { fun peopleAutomation(): PeopleAutomation; fun peopleRepository(): PeopleRepository }

class PeopleWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val dependencies = EntryPointAccessors.fromApplication(applicationContext, PeopleDependencies::class.java)
        val account = inputData.getLong("account", 0); val chat = inputData.getLong("chat", 0)
        return try {
            if (withTimeoutOrNull(8 * 60_000L) { dependencies.peopleAutomation().runBatch(account, chat) } != false) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val progress = dependencies.peopleRepository().progress
            val previous = progress.value
            if (!previous.running) progress.compareAndSet(previous, PeopleProgress(account, chat,
                stage = "Automatic analysis will retry. Check photo access, connection and cloud recovery if it stays paused."))
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }
}
