package com.allen.televault.feature.backup

import com.allen.televault.data.local.BackupCounts
import com.allen.televault.data.local.TransferEntity
import com.allen.televault.data.repository.BackupPreview
import com.allen.televault.data.repository.BackupRepository
import com.allen.televault.data.preferences.BackupPreferences
import com.allen.televault.domain.model.AuthState
import com.allen.televault.domain.model.Destination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Backup screen state, scoped by the active Telegram account and selected destination. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupFeatureState(
    scope: CoroutineScope,
    auth: kotlinx.coroutines.flow.Flow<AuthState>,
    destination: StateFlow<Destination?>,
    private val repository: BackupRepository,
    transferHistory: kotlinx.coroutines.flow.Flow<List<TransferEntity>>,
) {
    data class AccountCooldownSnapshot(val accountId: Long, val raw: String?)

    val preferences = repository.settings.stateIn(scope, SharingStarted.WhileSubscribed(5_000), BackupPreferences())
    private val storageScope = com.allen.televault.core.common.storageScope(auth, destination)
    val counts = storageScope.flatMapLatest { (account, chat) -> repository.counts(account, chat) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), BackupCounts())
    val ambiguousTransfers = storageScope.flatMapLatest { (account, chat) -> repository.ambiguousTransfers(account, chat) }
        .distinctUntilChanged()
        .map { rows -> rows.map(TransferEntity::toPresentation) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val activity = storageScope.flatMapLatest { (account, chat) -> repository.activity(account, chat) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), "No backup scan yet")
    val throughput = repository.throughput.asStateFlow()
    val lastIndex = storageScope.flatMapLatest { (account, chat) -> repository.indexStatus(account, chat) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null as Long?)
    val preview = MutableStateFlow<BackupPreview?>(null)
    val cooldown = auth.map { it.accountId }.distinctUntilChanged().flatMapLatest { account ->
        (if (account == 0L) flowOf(null) else repository.cooldown(account))
            .map { AccountCooldownSnapshot(account, it) }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), AccountCooldownSnapshot(0L, null))
    val transferHistory = transferHistory.map { rows -> rows.map(TransferEntity::toPresentation) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun cooldownRemainingMillis(raw: String?): Long? = repository.cooldownRemainingMillis(raw)
}

private fun TransferEntity.toPresentation() = BackupTransferItem(
    id, accountId, chatId, direction, state, name, sourceUri, mimeType, totalBytes,
    transferredBytes, cloudKey, sha256, pendingMessageId, createdAt, error, originalCreatedAt,
)
