package com.allen.televault

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.allen.televault.feature.photos.ViewerZoom
import com.allen.televault.feature.photos.viewerGestures
import com.allen.televault.feature.photos.MediaActionButtons
import com.allen.televault.feature.photos.MediaLoadingPreview
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MediaViewerPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun holdingEditedPhotoShowsOriginalUntilRelease() {
        val bitmap = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        compose.setContent {
            com.allen.televault.feature.editor.EditPreview(bitmap,
                com.allen.televault.domain.media.MediaEdits(filter = com.allen.televault.domain.media.MediaFilter.Mono),
                cropping = true, allowCompare = true, onFinish = {}, onCrop = { error("Comparison must preserve crop") })
        }
        val preview = compose.onNodeWithContentDescription("Edit preview")
        preview.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(900)
        compose.onNodeWithText("Original").assertIsDisplayed()
        preview.performTouchInput { up() }
        compose.onNodeWithText("Original").assertDoesNotExist()
    }

    @Test fun loadingPreviewHasNoByteTextOrProgressIndicator() {
        compose.setContent { MaterialTheme { MediaLoadingPreview(null, "Photo") } }
        compose.onNodeWithTag("media-loading-preview").assertIsDisplayed()
        compose.onAllNodesWithText("Downloading", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("SHA-256", substring = true).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
    }

    @Test fun highlightedFreeUpActionAcceptsTapsOnLabelAndIcon() {
        var calls = 0
        compose.setContent {
            MaterialTheme {
                MediaActionButtons(highlighted = com.allen.televault.feature.home.VaultViewModel.MediaAction.FreeUpSpace,
                    addEnabled = true, freeUpEnabled = true, binEnabled = true, downloadEnabled = true,
                    shareEnabled = true, onAddToAlbum = {}, onFreeUpSpace = { calls++ },
                    onBin = {}, onDownload = {}, onShare = {})
            }
        }
        compose.onNodeWithTag("drawer_action_Free up space").assertIsEnabled().performTouchInput {
            click(percentOffset(0.5f, 0.3f))
        }
        compose.onNodeWithText("Free up space", useUnmergedTree = true).performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, calls) }
    }

    @Test fun disabledFreeUpActionDoesNotRunAndOtherSharedActionsStillWork() {
        var freeUpCalls = 0
        var shareCalls = 0
        compose.setContent {
            MaterialTheme {
                MediaActionButtons(addEnabled = true, freeUpEnabled = false, binEnabled = true,
                    downloadEnabled = true, shareEnabled = true, onAddToAlbum = {},
                    onFreeUpSpace = { freeUpCalls++ }, onBin = {}, onDownload = {}, onShare = { shareCalls++ })
            }
        }
        compose.onNodeWithTag("drawer_action_Free up space").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(0, freeUpCalls) }
        compose.onNodeWithTag("drawer_action_Share").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, shareCalls) }
    }

    @Test fun doubleTapAnimatesAndRestoresFitWithoutTogglingControls() {
        val zoom = ViewerZoom()
        var taps = 0
        compose.setContent { Box(Modifier.fillMaxSize().testTag("zoom").viewerGestures(zoom, 1f) { taps++ }) }
        compose.mainClock.autoAdvance = false
        val surface = compose.onNodeWithTag("zoom")
        surface.performTouchInput { doubleClick(percentOffset(.25f, .5f)) }
        compose.mainClock.advanceTimeBy(110)
        compose.runOnIdle {
            assertTrue(zoom.transform.scale > 1f && zoom.transform.scale < 2.5f)
            assertTrue(zoom.transform.x > 0f)
        }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertEquals(2.5f, zoom.transform.scale, .001f) }
        surface.performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle {
            assertFalse(zoom.zoomed)
            assertEquals(0, taps)
        }
        compose.mainClock.autoAdvance = true
    }
}
