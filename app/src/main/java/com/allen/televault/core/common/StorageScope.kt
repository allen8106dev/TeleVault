package com.allen.televault.core.common

import com.allen.televault.domain.model.AuthState
import com.allen.televault.domain.model.Destination
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Connection text and channel titles must not restart account-scoped database observations. */
internal fun storageScope(auth: Flow<AuthState>, destination: Flow<Destination?>): Flow<Pair<Long, Long>> =
    combine(auth, destination) { account, selected -> account.accountId to (selected?.id ?: 0L) }
        .distinctUntilChanged()
