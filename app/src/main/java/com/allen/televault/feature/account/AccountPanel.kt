package com.allen.televault.feature.account

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.allen.televault.data.repository.BackupCooldown
import com.allen.televault.domain.model.AccountInfo
import com.allen.televault.domain.model.AuthStep
import com.allen.televault.domain.model.CloudStorageStats
import com.allen.televault.domain.model.humanSize
import com.allen.televault.feature.backup.BackupPresentation
import com.allen.televault.feature.home.VaultViewModel
import java.io.File

@Composable
fun AccountProfileButton(
    accountInfo: AccountInfo?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(38.dp)
            .clip(CircleShape)
            .testTag("account_profile_button"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        val photoPath = accountInfo?.profilePhotoPath
        val hasLocalPhoto = remember(photoPath) {
            photoPath != null && File(photoPath).exists()
        }
        if (hasLocalPhoto && photoPath != null) {
            AsyncImage(
                model = File(photoPath),
                contentDescription = "Account panel",
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
            )
        } else {
            val initial = accountInfo?.displayName?.trim()?.firstOrNull()?.uppercaseChar()
            if (initial != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = initial.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.AccountCircle,
                        contentDescription = "Account panel",
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
fun AccountPanelOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    vm: VaultViewModel,
    onNavigateToPhotosAndSelect: () -> Unit,
    onNavigateToBackupSettings: () -> Unit,
) {
    BackHandler(enabled = visible, onBack = onDismiss)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(250)),
        exit = fadeOut(animationSpec = tween(200)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.54f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .testTag("account_panel_scrim"),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(initialOffsetX = { it }, animationSpec = tween(300)) + fadeIn(animationSpec = tween(300)),
        exit = slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(250)) + fadeOut(animationSpec = tween(250)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = 420.dp)
                    .fillMaxWidth(0.92f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .testTag("account_panel_surface"),
                shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 6.dp,
            ) {
                AccountPanelContent(
                    vm = vm,
                    onDismiss = onDismiss,
                    onNavigateToPhotosAndSelect = onNavigateToPhotosAndSelect,
                    onNavigateToBackupSettings = onNavigateToBackupSettings,
                )
            }
        }
    }
}

@Composable
private fun AccountPanelContent(
    vm: VaultViewModel,
    onDismiss: () -> Unit,
    onNavigateToPhotosAndSelect: () -> Unit,
    onNavigateToBackupSettings: () -> Unit,
) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val accountInfo by vm.accountInfo.collectAsStateWithLifecycle()
    val storageStats by vm.storageStats.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val backupPrefs by vm.backupPrefs.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val counts by vm.backupCounts.collectAsStateWithLifecycle()
    val activity by vm.backupActivity.collectAsStateWithLifecycle()
    val cooldown by vm.backupCooldown.collectAsStateWithLifecycle()

    var showLogoutConfirm by remember { mutableStateOf(false) }
    val panelScroll = rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(panelScroll)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Panel Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "TeleVault",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("account_panel_close_button"),
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close account panel")
            }
        }

        LazyColumn(
            state = panelScroll,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // Account Information Card
            item {
                AccountInfoCard(
                    authStep = auth.step,
                    accountInfo = accountInfo,
                    busy = busy,
                    onSignOut = { showLogoutConfirm = true },
                )
            }

            // Cloud Storage Statistics Card
            item {
                StorageStatisticsCard(stats = storageStats)
            }

            // Backup Control Card
            item {
                BackupControlCard(
                    vm = vm,
                    auth = auth,
                    destinationId = destination?.id,
                    backupPrefs = backupPrefs,
                    prefs = prefs,
                    busy = busy,
                    counts = counts,
                    activity = activity,
                    cooldownRaw = cooldown.raw.takeIf { cooldown.accountId == auth.accountId && auth.accountId != 0L },
                    onNavigateToBackupSettings = {
                        onDismiss()
                        onNavigateToBackupSettings()
                    },
                )
            }

            // Free Up Space Card
            item {
                FreeUpSpaceCard(
                    onClick = {
                        onDismiss()
                        onNavigateToPhotosAndSelect()
                    },
                )
            }
        }
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            title = { Text("Sign out of Telegram?") },
            text = {
                Text("TeleVault relies on its Telegram session to access cloud storage. Active transfers will stop. Cloud files stay safe in your private channel.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutConfirm = false
                        vm.logout()
                        onDismiss()
                    },
                    modifier = Modifier.testTag("account_panel_logout_confirm"),
                ) {
                    Text("Sign out")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false }) {
                    Text("Stay connected")
                }
            },
        )
    }
}

@Composable
private fun AccountInfoCard(
    authStep: AuthStep,
    accountInfo: AccountInfo?,
    busy: Boolean,
    onSignOut: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("account_info_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val photoPath = accountInfo?.profilePhotoPath
                val hasLocalPhoto = remember(photoPath) {
                    photoPath != null && File(photoPath).exists()
                }

                if (hasLocalPhoto && photoPath != null) {
                    AsyncImage(
                        model = File(photoPath),
                        contentDescription = "Telegram profile photo",
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    val initial = accountInfo?.displayName?.trim()?.firstOrNull()?.uppercaseChar()
                    if (initial != null) {
                        Surface(
                            modifier = Modifier.size(60.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = initial.toString(),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.AccountCircle,
                            contentDescription = null,
                            modifier = Modifier.size(60.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val displayName = accountInfo?.displayName?.ifBlank { null }
                        ?: if (authStep == AuthStep.READY) "Telegram User" else "Not connected"
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    accountInfo?.username?.let { username ->
                        Text(
                            text = "@$username",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    accountInfo?.phoneNumber?.let { phone ->
                        Text(
                            text = phone,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }


                }
            }

            if (authStep == AuthStep.READY) {
                OutlinedButton(
                    onClick = onSignOut,
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("account_panel_logout_button"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Sign out of Telegram")
                }
            }
        }
    }
}

@Composable
private fun StorageStatisticsCard(stats: CloudStorageStats) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("account_storage_stats_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Your TeleVault Storage",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            val fileCountFormatted = java.text.NumberFormat.getIntegerInstance().format(stats.fileCount)
            Text(
                text = "$fileCountFormatted files backed up",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            // Playful infinity presentation
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "1% of ∞ used",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "${humanSize(stats.totalBytes)} of ∞ GB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Extremely small decorative progress bar
            LinearProgressIndicator(
                progress = { 0.01f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

@Composable
private fun BackupControlCard(
    vm: VaultViewModel,
    auth: com.allen.televault.domain.model.AuthState,
    destinationId: Long?,
    backupPrefs: com.allen.televault.data.preferences.BackupPreferences,
    prefs: com.allen.televault.data.preferences.Preferences?,
    busy: Boolean,
    counts: com.allen.televault.data.local.BackupCounts,
    activity: String,
    cooldownRaw: String?,
    onNavigateToBackupSettings: () -> Unit,
) {
    val isConfiguredForCurrentDestination = BackupPresentation.configuredForCurrentStorage(backupPrefs, auth.accountId, destinationId)
    val isEnabledForCurrentDestination = BackupPresentation.enabledForCurrentStorage(backupPrefs, auth.accountId, destinationId)

    val cooldownRemaining = vm.cooldownRemainingMillis(cooldownRaw)
    val isCooldownActive = BackupPresentation.cooldownVisible(
        stateAccount = auth.accountId,
        currentAccount = auth.accountId,
        raw = cooldownRaw,
        remainingMillis = cooldownRemaining,
    )

    val waitConditions = buildList {
        if (prefs?.wifiOnly != false) add("Wi-Fi")
        if (prefs?.chargingOnly == true) add("charging")
    }.joinToString(" and ")

    val statusText = when {
        !isConfiguredForCurrentDestination -> "Set up for this storage"
        !isEnabledForCurrentDestination -> "Off"
        backupPrefs.paused -> "Paused"
        isCooldownActive -> "Waiting for Telegram"
        counts.failed > 0 -> "Needs attention"
        counts.uploading > 0 || activity.contains("Backing up", ignoreCase = true) -> "Backing up"
        counts.pending > 0 -> if (waitConditions.isNotBlank()) "Waiting for $waitConditions" else "Waiting for Android scheduling"
        counts.eligible > 0 && counts.completed >= counts.eligible -> "Backup complete"
        activity.contains("Scan finished", ignoreCase = true) -> "Backup is up to date"
        else -> "Ready"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("account_backup_control_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("account_backup_switch")
                    .toggleable(isEnabledForCurrentDestination, enabled = !busy, role = Role.Switch, onValueChange = { enable ->
                        if (auth.step != com.allen.televault.domain.model.AuthStep.READY) {
                            vm.message.value = "Connect Telegram before setting up automatic backup."
                        } else if (destinationId == null) {
                            vm.message.value = "Choose your private storage destination before setting up automatic backup."
                        } else if (!enable && isEnabledForCurrentDestination) {
                            vm.disableBackup()
                        } else if (enable) {
                            if (isConfiguredForCurrentDestination) {
                                vm.enableExistingBackup()
                            } else {
                                onNavigateToBackupSettings()
                            }
                        }
                    }),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automatic backup",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Switch(checked = isEnabledForCurrentDestination, onCheckedChange = null, enabled = !busy)
            }

            HorizontalDivider()

            // Wi-Fi requirement
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("account_wifi_switch")
                    .toggleable(prefs?.wifiOnly != false, enabled = !busy, role = Role.Switch, onValueChange = { vm.wifi(it) }),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Require Wi-Fi",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (prefs?.wifiOnly != false) "Back up only on Wi-Fi" else "May also use mobile data",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = prefs?.wifiOnly != false, onCheckedChange = null, enabled = !busy)
            }

            // Charging requirement
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("account_charging_switch")
                    .toggleable(prefs?.chargingOnly == true, enabled = !busy, role = Role.Switch, onValueChange = { vm.charging(it) }),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Require charging",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (prefs?.chargingOnly == true) "Back up only while phone is charging" else "Charging not required",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = prefs?.chargingOnly == true, onCheckedChange = null, enabled = !busy)
            }

            if (isEnabledForCurrentDestination && !backupPrefs.paused) {
                TextButton(onClick = vm::backupNow, enabled = !busy && !isCooldownActive) {
                    Icon(Icons.Default.Sync, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Back up now")
                }
            }
            OutlinedButton(
                onClick = onNavigateToBackupSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Manage backup & transfers")
                Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun FreeUpSpaceCard(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("account_free_up_space_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.CleaningServices,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Column {
                    Text(
                        text = "Free up space",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Remove local originals that are safely backed up",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Button(
                onClick = onClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("account_free_up_space_button"),
            ) {
                Icon(Icons.Default.Checklist, null)
                Spacer(Modifier.width(8.dp))
                Text("Review & select device media")
            }
        }
    }
}

