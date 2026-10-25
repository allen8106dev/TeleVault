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
        compose.onNodeWithText("Drive").performClick()
        compose.onNodeWithText("Everything, in place").assertIsDisplayed()
        compose.onNodeWithText("Transfers").performClick()
        compose.onNodeWithText("On the move").assertIsDisplayed()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Make it yours").assertIsDisplayed()
        compose.onNodeWithText("ACCOUNT").assertIsDisplayed()
    }
}
