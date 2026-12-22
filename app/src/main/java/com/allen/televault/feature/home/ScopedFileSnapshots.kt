package com.allen.televault.feature.home

import com.allen.televault.data.local.CloudFileEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

/** Used by one stateIn collector; retain its last loaded result across subscription pauses. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun scopedFileSnapshots(
    scopes: Flow<Pair<Long, Long>>,
    files: (Long, Long) -> Flow<List<CloudFileEntity>>,
): Flow<VaultViewModel.FilesSnapshot> {
    var last = VaultViewModel.FilesSnapshot()
    return scopes.flatMapLatest { (account, chat) ->
        files(account, chat)
            .map { VaultViewModel.FilesSnapshot(loaded = true, items = it, accountId = account, chatId = chat) }
            .onStart { emit(last.takeIf { it.loadedFor(account, chat) } ?: VaultViewModel.FilesSnapshot(accountId = account, chatId = chat)) }
            .onEach { last = it }
    }
}
