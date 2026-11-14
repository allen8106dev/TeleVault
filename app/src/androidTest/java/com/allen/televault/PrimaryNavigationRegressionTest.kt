package com.allen.televault

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.compose.*
import com.allen.televault.core.navigation.openPrimaryDestination
import org.junit.Rule
import org.junit.Test

/** Exercises a real saved navigation stack without signing in or touching production storage. */
class PrimaryNavigationRegressionTest {
    @get:Rule val compose=createComposeRule()
    @Test fun photosDoesNotRestoreSettingsFromTheStartTabsSavedStack() {
        compose.setContent {
            val nav=rememberNavController()
            Column {
                TextButton(onClick={nav.openPrimaryDestination("photos")}) { Text("Open Photos tab") }
                TextButton(onClick={nav.openPrimaryDestination("settings")}) { Text("Open Settings tab") }
                NavHost(nav,startDestination="photos") {
                    composable("photos") { Text("Photo library content") }
                    composable("settings") { Text("Account setup content") }
                }
            }
            LaunchedEffect(Unit) { nav.navigate("settings") }
        }
        compose.onNodeWithText("Account setup content").assertIsDisplayed()
        repeat(3) {
            compose.onNodeWithText("Open Photos tab").performClick()
            compose.onNodeWithText("Photo library content").assertIsDisplayed()
            compose.onNodeWithText("Account setup content").assertDoesNotExist()
            compose.onNodeWithText("Open Settings tab").performClick()
            compose.onNodeWithText("Account setup content").assertIsDisplayed()
        }
    }
}
