package com.allen.televault

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.allen.televault.feature.photos.PhotoBrowsePolicy
import com.allen.televault.feature.photos.PhotosTimelineGrid
import com.allen.televault.feature.photos.photoGridPinch
import com.allen.televault.feature.photos.photoTileTransition
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhotoGridPinchTest {
    @get:Rule val compose = createComposeRule()
    @Test fun changingDensityHasAnIntermediateVisualSize() {
        var mode by mutableIntStateOf(0)
        compose.setContent {
            val state = rememberLazyGridState()
            PhotosTimelineGrid(state, GridCells.Fixed(PhotoBrowsePolicy.columns(mode)), Modifier.fillMaxSize()) {
                items(30, key = { it }) { index ->
                    Box(photoTileTransition(PhotoBrowsePolicy.columns(mode), 1f).testTag("tile-$index"))
                }
            }
        }
        val before = compose.onNodeWithTag("tile-0").fetchSemanticsNode().boundsInRoot.width
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { mode = 1 }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(160)
        val during = compose.onNodeWithTag("tile-0").fetchSemanticsNode().boundsInRoot.width
        compose.mainClock.advanceTimeBy(500)
        val after = compose.onNodeWithTag("tile-0").fetchSemanticsNode().boundsInRoot.width
        assertTrue("Tiles should visibly resize between density modes", during > before && during < after)
        compose.mainClock.autoAdvance = true
    }

    @Test fun aPinchChangesOneDensityStepWithoutOpeningAPhotoAndStillAllowsScrolling() {
        var mode by mutableIntStateOf(0)
        var clicks = 0
        lateinit var state: LazyGridState
        compose.setContent {
            state = rememberLazyGridState()
            MaterialTheme {
                PhotosTimelineGrid(state, GridCells.Fixed(PhotoBrowsePolicy.columns(mode)), Modifier.fillMaxSize(),
                    gridModifier = Modifier.testTag("pinch-grid").photoGridPinch(mode, { mode = it })) {
                    items(200, key = { it }) { Box(photoTileTransition(PhotoBrowsePolicy.columns(mode), 1f).clickable { clicks++ }) }
                }
            }
        }
        fun enlarge() = compose.onNodeWithTag("pinch-grid").performTouchInput {
            pinch(start0 = Offset(center.x - 25, center.y), end0 = Offset(center.x - 125, center.y),
                start1 = Offset(center.x + 25, center.y), end1 = Offset(center.x + 125, center.y))
        }
        enlarge()
        compose.runOnIdle { assertEquals(1, mode); assertEquals(0, clicks) }
        enlarge()
        compose.runOnIdle { assertEquals(2, mode); assertEquals(0, clicks) }
        compose.onNodeWithTag("pinch-grid").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(state.firstVisibleItemIndex > 0) }
    }
}
