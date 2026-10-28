package com.allen.televault

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.allen.televault.domain.model.AccountInfo
import com.allen.televault.feature.account.AccountProfileButton
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AccountPanelUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun profileButtonDisplaysInitialWhenPhotoIsMissing() {
        var clicked = false
        compose.setContent {
            MaterialTheme {
                AccountProfileButton(
                    accountInfo = AccountInfo(displayName = "TeleVault Tester"),
                    onClick = { clicked = true },
                )
            }
        }

        compose.onNodeWithTag("account_profile_button").assertIsDisplayed()
        compose.onNodeWithText("T").assertIsDisplayed()
        compose.onNodeWithTag("account_profile_button").performClick()
        assertTrue(clicked)
    }

    @Test
    fun profileButtonDisplaysDefaultIconWhenAccountInfoIsNull() {
        compose.setContent {
            MaterialTheme {
                AccountProfileButton(
                    accountInfo = null,
                    onClick = {},
                )
            }
        }

        compose.onNodeWithTag("account_profile_button").assertIsDisplayed()
    }
}

