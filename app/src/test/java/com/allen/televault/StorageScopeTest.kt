package com.allen.televault

import com.allen.televault.core.common.storageScope
import com.allen.televault.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StorageScopeTest {
    @Test fun connectionAndTitleChangesDoNotRestartQueriesButAccountAndDestinationChangesDo() = runBlocking {
        withTimeout(5_000) {
            val auth = MutableStateFlow(AuthState(AuthStep.READY, accountId = 7))
            val destination = MutableStateFlow<Destination?>(Destination(-100, "Vault"))
            val starts = Channel<Pair<Long, Long>>(Channel.UNLIMITED)
            val observer = storageScope(auth, destination).flatMapLatest { selected ->
                flow<Unit> { starts.send(selected); awaitCancellation() }
            }.launchIn(CoroutineScope(coroutineContext + Dispatchers.Unconfined))
            try {
                assertEquals(7L to -100L, starts.receive())
                auth.value = auth.value.copy(detail = "Reconnecting")
                destination.value = Destination(-100, "Renamed vault")
                auth.value = auth.value.copy(step = AuthStep.STARTING)
                yield()
                destination.value = Destination(-200, "Other vault")
                assertEquals(7L to -200L, starts.receive())
                auth.value = AuthState(AuthStep.READY, accountId = 8)
                assertEquals(8L to -200L, starts.receive())
                destination.value = null
                assertEquals(8L to 0L, starts.receive())
                assertTrue(starts.tryReceive().isFailure)
            } finally { observer.cancelAndJoin() }
        }
    }
}
