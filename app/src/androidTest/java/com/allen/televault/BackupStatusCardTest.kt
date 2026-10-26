package com.allen.televault

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.foundation.layout.Column
import com.allen.televault.core.navigation.BackupPauseResumeControl
import com.allen.televault.core.navigation.BackupStatusSurface
import com.allen.televault.feature.home.BackupControlAction
import org.junit.Rule
import org.junit.Test

class BackupStatusCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun resumeControlIsInsideOneMainBackupStatusCard() {
        compose.setContent {
            MaterialTheme {
                BackupStatusSurface {
                    Column {
                        BackupPauseResumeControl(BackupControlAction.RESUME) {}
                    }
                }
            }
        }

        compose.onNodeWithTag("backup_status_card").assertIsDisplayed()
        compose.onNodeWithText("Resume backup").assertIsDisplayed()
        compose.onNode(hasText("Resume backup").and(hasAnyAncestor(hasTestTag("backup_status_card")))).assertIsDisplayed()
        compose.onAllNodesWithText("Resume backup").assertCountEquals(1)
    }

    @Test fun pauseControlUsesTheSameMainCard() {
        compose.setContent {
            MaterialTheme {
                BackupStatusSurface {
                    BackupPauseResumeControl(BackupControlAction.PAUSE) {}
                }
            }
        }
        compose.onNode(hasText("Pause backup").and(hasAnyAncestor(hasTestTag("backup_status_card")))).assertIsDisplayed()
        compose.onAllNodesWithText("Resume backup").assertCountEquals(0)
    }
}
