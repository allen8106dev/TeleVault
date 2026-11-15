package com.allen.televault

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.allen.televault.feature.photos.PhotosTimelineGrid
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Gesture regressions against the production grid/scrollbar, with test-only media cells. */
class PhotosTimelineScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun swipeAlongRightEdgeContinuesFlingingAfterFingerLifts() = assertFlingContinues(true)

    @Test fun swipeInCenterContinuesFlingingAfterFingerLifts() = assertFlingContinues(false)

    private fun assertFlingContinues(atRightEdge: Boolean) {
        lateinit var state: LazyGridState
        compose.setContent {
            state = rememberLazyGridState()
            MaterialTheme {
                PhotosTimelineGrid(state, GridCells.Fixed(3), Modifier.fillMaxSize().testTag("photos_timeline")) {
                    items(600, key = { it }) { Box(Modifier.aspectRatio(1f)) }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("photos_timeline").performTouchInput {
            val x = if (atRightEdge) width - 2f else width / 2f
            swipe(Offset(x, height * .85f), Offset(x, height * .35f), durationMillis = 150)
        }
        compose.mainClock.advanceTimeBy(32)
        var before = 0 to 0
        compose.runOnIdle { before = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
        compose.mainClock.advanceTimeBy(160)
        compose.runOnIdle {
            val after = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
            assertTrue("Releasing a normal swipe must leave native fling motion running: $before -> $after",
                after.first > before.first || after.first == before.first && after.second > before.second)
        }
        compose.mainClock.autoAdvance = true
    }
}
