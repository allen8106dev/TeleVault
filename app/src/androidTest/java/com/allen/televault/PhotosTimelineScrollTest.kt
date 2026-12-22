package com.allen.televault

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.allen.televault.feature.photos.PhotosTimelineGrid
import com.allen.televault.feature.photos.TimelineMonths
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Gesture regressions against the production grid/scrollbar, with test-only media cells. */
class PhotosTimelineScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun swipeAlongRightEdgeContinuesFlingingAfterFingerLifts() = assertFlingContinues(true)

    @Test fun swipeInCenterContinuesFlingingAfterFingerLifts() = assertFlingContinues(false)

    @Test fun grabbingBesideTheGripShowsTheMonthAndDragsToBothEnds() {
        lateinit var state: LazyGridState
        compose.setContent {
            state = rememberLazyGridState()
            val months = remember {
                TimelineMonths(listOf("June 2026" to List(299) { it }, "April 2025" to List(300) { it }))
            }
            MaterialTheme {
                PhotosTimelineGrid(state, GridCells.Fixed(3), Modifier.fillMaxSize().testTag("timeline"),
                    months = months) {
                    items(601, key = { it.toString() }) { Box(Modifier.aspectRatio(1f)) }
                }
            }
        }
        val timeline = compose.onNodeWithTag("timeline")
        // Start to the left of the visible grip. Touch alone should reveal the date.
        timeline.performTouchInput { down(Offset(width - 44.dp.toPx(), 38.dp.toPx())) }
        compose.onNodeWithText("June 2026").assertIsDisplayed()
        compose.runOnIdle { assertTrue(!state.canScrollBackward) }
        timeline.performTouchInput { moveTo(Offset(width * .7f, height * .74f)) }
        compose.onNodeWithText("April 2025").assertIsDisplayed()
        compose.runOnIdle { assertTrue(state.firstVisibleItemIndex in 300..540) }
        timeline.performTouchInput { moveTo(Offset(width * .7f, height - 1f)) }
        compose.runOnIdle { assertTrue(!state.canScrollForward) }
        timeline.performTouchInput {
            moveTo(Offset(width * .7f, 1f))
            up()
        }
        compose.runOnIdle { assertTrue(!state.canScrollBackward) }
    }

    @Test fun dateTracksEachMoveAndReversalAndStaysVisibleThroughALongHold() {
        val sections = listOf("July 2026", "June 2026", "January 2025").map { it to List(200) { it } }
        compose.setContent {
            val months = remember { TimelineMonths(sections) }
            MaterialTheme {
                PhotosTimelineGrid(rememberLazyGridState(), GridCells.Fixed(3), Modifier.fillMaxSize().testTag("timeline"),
                    months = months, hasMemories = true) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.aspectRatio(3f)) }
                    sections.forEach { (_, photos) ->
                        item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.aspectRatio(5f)) }
                        items(photos.size) { Box(Modifier.aspectRatio(1f)) }
                    }
                }
            }
        }
        val timeline = compose.onNodeWithTag("timeline")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        timeline.performTouchInput { down(Offset(width - 24.dp.toPx(), 38.dp.toPx())) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("July 2026").assertIsDisplayed()
        fun move(fraction: Float, expected: String) {
            timeline.performTouchInput { moveTo(Offset(width - 24.dp.toPx(), height * fraction)) }
            // Inspect the next frame. Waiting for idle here would mask a label that only
            // appears after the new grid rows have settled.
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText(expected).assertIsDisplayed()
        }
        move(.46f, "June 2026")
        move(.82f, "January 2025")
        move(.54f, "June 2026")
        compose.mainClock.advanceTimeBy(1_100)
        compose.onNodeWithText("June 2026").assertIsDisplayed()
        move(.19f, "July 2026")
        timeline.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_100)
        compose.onNodeWithText("July 2026").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
    }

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
