package com.allen.televault

import androidx.compose.ui.test.*
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.runtime.*
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Box
import android.widget.VideoView
import com.allen.televault.feature.photos.VideoPlayerSurface
import androidx.lifecycle.ViewModelProvider
import com.allen.televault.feature.files.DriveMediaViewerLayer
import com.allen.televault.feature.files.DriveScreen
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.feature.photos.PhotoViewer
import com.allen.televault.feature.files.onDriveFileSelected
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.ManagedFolderEntity
import com.allen.televault.domain.model.AuthState
import com.allen.televault.domain.model.AuthStep
import com.allen.televault.feature.home.VaultViewModel
import org.junit.Rule
import org.junit.Test

class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    // MainActivity already owns a ComposeView. Replace that view's content for viewer fixtures.
    private fun setScreen(content: @Composable () -> Unit) {
        compose.runOnUiThread { compose.activity.setContent(content = content) }
    }
    @Test fun primaryNavigationWorksWithoutTelegramCredentials() {
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithTag("hamburger_button").fetchSemanticsNodes().isNotEmpty() }
        if (compose.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Skip").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("hamburger_button").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("hamburger_button").performClick()
        compose.onNodeWithTag("nav_photos").performClick()
        compose.onNodeWithContentDescription("Search photos").assertIsDisplayed()
        // Revisit the start tab after Settings has a saved back stack. It must not restore Settings.
        compose.onNodeWithTag("hamburger_button").performClick()
        compose.onNodeWithTag("nav_settings").performClick()
        compose.onNodeWithTag("hamburger_button").performClick()
        compose.onNodeWithTag("nav_photos").performClick()
        compose.onNodeWithContentDescription("Search photos").assertIsDisplayed()
        compose.onNodeWithTag("hamburger_button").performClick()
        compose.onNodeWithTag("nav_files").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("A home for every file").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("A home for every file").assertIsDisplayed()
        compose.onNodeWithTag("hamburger_button").performClick()
        compose.onNodeWithTag("nav_backup").performClick()
        compose.onNodeWithText("Automatic backup is off").assertIsDisplayed()
        compose.onNodeWithTag("hamburger_button").performClick()
        compose.onNodeWithTag("nav_settings").performClick()
        compose.onNodeWithText("Connect your Telegram").assertIsDisplayed()
    }

    @Test fun closingMediaViewerReturnsToTheSameMyDriveFolder() {
        val vm = ViewModelProvider(compose.activity)[VaultViewModel::class.java]
        val now = System.currentTimeMillis()
        val folder = ManagedFolderEntity("trips", 7, -100, null, "Trips", "trips", now, now)
        val image = CloudFileEntity("7:-100:1", "photo-1", 7, -100, 1, 4,
            "trip.jpg", "image/jpeg", 42, now, now, "ab".repeat(32), folder = "Trips", folderId = folder.id)
        setScreen {
            var viewer by remember { mutableStateOf<CloudFileEntity?>(null) }
            Box {
                DriveScreen(listOf(image), listOf(folder), null, AuthState(AuthStep.CLOSED), vm,
                    onConnect = {}, onFile = { file -> onDriveFileSelected(file, { viewer = it }, {}) })
                DriveMediaViewerLayer(viewer, listOf(image), vm,
                    onDismiss = { viewer = null }, onDownload = {})
            }
        }

        compose.onNodeWithText("Trips").performClick()
        compose.onNodeWithText("trip.jpg").performClick()
        compose.onNodeWithContentDescription("Close photo").performClick()
        compose.onNodeWithText("trip.jpg").assertIsDisplayed()
        compose.onAllNodesWithText("Trips").onFirst().assertIsDisplayed()
    }

    @Test fun videoSurfaceIsAttachedWhilePreparationOverlayIsVisible() {
        setScreen {
            VideoPlayerSurface(prepared = false, error = null) {
                androidx.compose.ui.viewinterop.AndroidView(factory = { android.view.TextureView(it) },
                    modifier = androidx.compose.ui.Modifier.testTag("shared-video-player"))
            }
        }

        compose.onNodeWithTag("shared-video-player").assertExists()
        compose.onNodeWithTag("video-loading-overlay").assertIsDisplayed()
        compose.onNodeWithTag("media-loading-preview").assertIsDisplayed()
        compose.onNodeWithText("Preparing local video playback...").assertDoesNotExist()
    }

    @Test fun preparedVideoRemovesPreparationOverlayAndKeepsPlayerSurface() {
        setScreen {
            VideoPlayerSurface(prepared = true, error = null) {
                androidx.compose.ui.viewinterop.AndroidView(factory = { android.view.TextureView(it) },
                    modifier = androidx.compose.ui.Modifier.testTag("shared-video-player"))
            }
        }

        compose.onNodeWithTag("shared-video-player").assertExists()
        compose.onNodeWithTag("video-loading-overlay").assertDoesNotExist()
        compose.onNodeWithText("Preparing local video playback...").assertDoesNotExist()
    }

    @Test fun photosDeviceVideoUsesTheSharedAttachedPlayerSurface() {
        val vm = ViewModelProvider(compose.activity)[VaultViewModel::class.java]
        val video = GalleryItem("device-video", "clip.mp4", "content://test/video/1", 1,
            isVideo = true, status = "On device", deviceUri = "content://test/video/1")
        setScreen { PhotoViewer(listOf(video), 0, vm, {}, {}, {}) }

        compose.onNodeWithTag("shared-video-player").assertExists()
    }

    @Test fun viewerKeepsPagerKeysAndCountConsistentAcrossSaveCopyGalleryRefreshes() {
        val vm = ViewModelProvider(compose.activity)[VaultViewModel::class.java]
        val originals = (0..7).map { index -> GalleryItem("refresh-$index", "photo-$index.jpg", "content://fixture/$index", 1,
            isVideo = false, status = "On device", deviceUri = "content://fixture/$index") }
        var library by mutableStateOf(originals)
        setScreen { PhotoViewer(library, 7, vm, {}, {}, {}) }
        compose.waitForIdle()
        compose.runOnIdle { library = originals.take(5) }
        compose.waitForIdle()
        compose.onNodeWithText("photo-7.jpg").assertIsDisplayed()
        compose.runOnIdle { library = emptyList() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close photo").assertIsDisplayed()
        compose.runOnIdle { library = originals.reversed() }
        compose.waitForIdle()
        compose.onNodeWithText("photo-7.jpg").assertIsDisplayed()
    }
}
