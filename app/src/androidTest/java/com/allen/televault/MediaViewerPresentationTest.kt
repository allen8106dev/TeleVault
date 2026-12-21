package com.allen.televault

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import coil3.size.Size
import com.allen.televault.feature.photos.LoadingPreviewBlur
import com.allen.televault.feature.photos.MediaActionButtons
import com.allen.televault.feature.photos.MediaLoadingPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MediaViewerPresentationTest {
    @get:Rule val compose = createComposeRule()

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

    @Test fun blurredPreviewSoftensEdgesWithoutChangingTheOriginalBitmap() = runBlocking {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0..15) for (x in 0..15) bitmap.setPixel(x, y, if (x < 8) Color.RED else Color.BLUE)
        val result = LoadingPreviewBlur.transform(bitmap, Size(256, 256))
        try {
            val edge = result.getPixel(result.width / 2, result.height / 2)
            assertTrue(Color.red(edge) > 0 && Color.blue(edge) > 0)
            assertTrue(result.width <= 64 && result.height <= 64)
            assertFalse(bitmap.isRecycled)
            assertEquals(Color.RED, bitmap.getPixel(0, 0))
        } finally { bitmap.recycle(); result.recycle() }
    }
}
