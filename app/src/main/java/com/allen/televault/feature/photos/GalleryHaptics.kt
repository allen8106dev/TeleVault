package com.allen.televault.feature.photos

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView

/** Suppress initial layout, idle refreshes and rapid repeats while fast-scrolling. */
internal class MonthHapticGate(private val minimumIntervalMs: Long = 80) {
    private var previous: String? = null
    private var lastPulse: Long? = null
    fun update(month: String?, scrolling: Boolean, now: Long): Boolean {
        val before = previous
        previous = month
        if (!scrolling || before == null || month == null || before == month) return false
        if (lastPulse?.let { now - it < minimumIntervalMs } == true) return false
        lastPulse = now
        return true
    }
}

@Composable
internal fun MonthScrollHaptics(
    state: LazyGridState, scrubbing: State<Boolean>, month: State<String?>,
) {
    val view = LocalView.current
    LaunchedEffect(state, month, view, scrubbing) {
        val gate = MonthHapticGate()
        snapshotFlow { (state.isScrollInProgress || scrubbing.value) to month.value }
            .collect { (scrolling, label) ->
                if (gate.update(label, scrolling, SystemClock.uptimeMillis())) {
                    view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34)
                        HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
                }
            }
    }
}
