package com.allen.televault.feature.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.*
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.domain.model.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class VaultViewModel @Inject constructor(val repository: VaultRepository, private val preferences: VaultPreferences, private val media: DeviceMediaRepository) : ViewModel() {
    val auth = repository.provider.auth
    val prefs = preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val destination = repository.destination.asStateFlow()
    val files = combine(auth, destination) { account, destination -> account.accountId to (destination?.id ?: 0) }
        .flatMapLatest { (account, chat) -> repository.files(account, chat) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val transfers = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { repository.transfers(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val candidates = MutableStateFlow<List<Destination>>(emptyList())
    val devicePhotos = MutableStateFlow<List<DevicePhoto>>(emptyList())
    val cacheBytes = MutableStateFlow(0L)

    init {
        viewModelScope.launch {
            auth.map { it.accountId }.distinctUntilChanged().collectLatest { account ->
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
    fun upload(uris: List<Uri>) { if (uris.isNotEmpty()) action("Files queued. Progress is in Transfers.") { repository.queueUpload(uris) } }
    fun download(file: CloudFileEntity) = action("Download queued. Save a copy after verification finishes.") { repository.queueDownload(file) }
    fun retry(id: String) = action { repository.retry(id) }
    fun cancel(id: String) = action { repository.cancel(id) }
    fun delete(file: CloudFileEntity) = action("Deleted from your Telegram storage.") { repository.delete(file) }
    fun rebuild() = action("Cloud index rebuilt from verified message metadata.") { repository.rebuildIndex() }
    fun export(file: CloudFileEntity, uri: Uri) = action("Verified copy saved to your chosen location.") { repository.export(file, uri) }
    fun theme(value: String) = action { preferences.theme(value) }
    fun wifi(value: Boolean) = action { preferences.wifi(value) }
    fun charging(value: Boolean) = action { preferences.charging(value) }
    fun refreshCache() { viewModelScope.launch { cacheBytes.value = repository.cacheBytes() } }
    fun clearCache() = action("Preview cache cleared.") { repository.clearCache(); cacheBytes.value = repository.cacheBytes() }
    fun loadDevicePhotos() { viewModelScope.launch { runCatching { media.photos() }.onSuccess { devicePhotos.value = it }.onFailure { message.value = "Device media could not be read. Check photo access in Android Settings." } } }
}
