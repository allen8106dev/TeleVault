package com.allen.televault.data.repository

import android.content.Context
import androidx.work.WorkManager
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.domain.model.Destination
import com.allen.televault.domain.repository.CloudStorageProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Owns account-scoped destination restore, selection, and consented creation. */
internal class CloudDestinationRepository(
    @param:ApplicationContext private val context: Context,
    private val provider: CloudStorageProvider,
    private val preferences: VaultPreferences,
    private val destination: MutableStateFlow<Destination?>,
    private val folders: CloudFolderRepository,
) {
    private val destinationMutex = Mutex()

    suspend fun restore(): Boolean {
        destination.value = null
        val account = provider.currentAccountId()
        val id = preferences.destination(account)
        if (id == 0L) return false
        destination.value = provider.verifyDestination(id)
        folders.seedAssociations(account, id)
        return true
    }

    suspend fun select(id: Long) = destinationMutex.withLock {
        val account = provider.currentAccountId()
        val verified = provider.verifyDestination(id)
        val backup = preferences.backup.first()
        if (backup.account == account && backup.chat != id) {
            preferences.backup(backup.copy(enabled = false, paused = true))
            WorkManager.getInstance(context).cancelAllWorkByTag(BackupRepository.TAG)
        }
        preferences.destination(account, verified.id)
        preferences.creationPending(account, false)
        destination.value = verified
    }

    suspend fun create() = destinationMutex.withLock {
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
}
