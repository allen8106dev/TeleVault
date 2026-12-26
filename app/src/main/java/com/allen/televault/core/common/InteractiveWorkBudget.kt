package com.allen.televault.core.common

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

/** Recognition yields between images/comparisons while any visible scroll surface is moving. */
internal class InteractiveWorkBudget {
    private val owners = mutableSetOf<Any>()
    private val busy = MutableStateFlow(false)
    @Synchronized fun scrolling(owner: Any, active: Boolean) {
        if (active) owners.add(owner) else owners.remove(owner)
        busy.value = owners.isNotEmpty()
    }
    // Coil cancels fetches when a cell leaves the viewport. Give transient cells
    // time to disappear before issuing a MediaStore binder call during a fling.
    suspend fun beforePreviewDecode() {
        if (busy.value) delay(64)
        currentCoroutineContext().ensureActive()
    }
    suspend fun awaitIdle() {
        currentCoroutineContext().ensureActive()
        if (busy.value) busy.first { !it }
    }
    companion object { val shared = InteractiveWorkBudget() }
}

@Composable
internal fun TrackScrolling(state: ScrollableState, scrubbing: State<Boolean>? = null) {
    val owner = remember(state) { Any() }
    DisposableEffect(owner) { onDispose { InteractiveWorkBudget.shared.scrolling(owner, false) } }
    LaunchedEffect(state, owner, scrubbing) {
        snapshotFlow { state.isScrollInProgress || scrubbing?.value == true }.collectLatest { moving ->
            if (!moving) delay(200)
            InteractiveWorkBudget.shared.scrolling(owner, moving)
        }
    }
}

@Composable
internal fun rememberTrackedScrollState(): androidx.compose.foundation.ScrollState {
    val state = androidx.compose.foundation.rememberScrollState()
    TrackScrolling(state)
    return state
}
