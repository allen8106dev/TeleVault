package com.allen.televault

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun primaryNavigationWorksWithoutTelegramCredentials() {
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText("Photos").fetchSemanticsNodes().isNotEmpty() }
        if (compose.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Skip").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Photos").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Photos").assertIsDisplayed()
        compose.onNodeWithText("Files").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("A home for every file").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("A home for every file").assertIsDisplayed()
        compose.onNodeWithText("Backup").performClick()
        compose.onNodeWithText("Automatic backup is off").assertIsDisplayed()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("ACCOUNT").assertIsDisplayed()
    }
}
