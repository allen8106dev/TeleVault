package com.allen.televault.core.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Animate only the entering layer: never retain a second gallery or restart its effects. */
@Composable
internal fun Modifier.pageEntrance(page: Any?): Modifier {
    val progress = remember { Animatable(1f) }
    val owner = remember { Any() }
    val distance = with(LocalDensity.current) { 12.dp.toPx() }
    DisposableEffect(owner) {
        onDispose { InteractiveWorkBudget.shared.scrolling(owner, false) }
    }
    LaunchedEffect(page) {
        InteractiveWorkBudget.shared.scrolling(owner, true)
        try {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(180))
        } finally {
            InteractiveWorkBudget.shared.scrolling(owner, false)
        }
    }
    return graphicsLayer {
        alpha = .8f + .2f * progress.value
        translationY = distance * (1f - progress.value)
    }
}
