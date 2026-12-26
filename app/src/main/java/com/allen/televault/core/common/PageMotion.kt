package com.allen.televault.core.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/** Animate only the entering layer: never retain a second gallery or restart its effects. */
@Composable
internal fun Modifier.pageEntrance(page: Any?): Modifier {
    val progress = remember { Animatable(1f) }
    // NavHost already fades a newly mounted destination. Only animate in-place changes.
    val initial = remember { androidx.compose.runtime.mutableStateOf(true) }
    val owner = remember { Any() }
    DisposableEffect(owner) {
        onDispose { InteractiveWorkBudget.shared.scrolling(owner, false) }
    }
    LaunchedEffect(page) {
        if (initial.value) {
            initial.value = false
            return@LaunchedEffect
        }
        InteractiveWorkBudget.shared.scrolling(owner, true)
        try {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(155))
        } finally {
            InteractiveWorkBudget.shared.scrolling(owner, false)
        }
    }
    return graphicsLayer {
        alpha = .48f + .52f * progress.value
    }
}
