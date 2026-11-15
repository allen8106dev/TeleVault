package com.allen.televault.feature.backup

import android.Manifest
import android.os.Build
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.navigation.compose.*
import com.allen.televault.data.preferences.Preferences
import com.allen.televault.data.preferences.BackupPreferences
import com.allen.televault.data.repository.BackupCooldown
import com.allen.televault.domain.model.*
import com.allen.televault.feature.backup.BackupControlAction
import com.allen.televault.feature.backup.BackupPresentation
import com.allen.televault.feature.home.VaultViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun BackupScreen(transfers: List<BackupTransferItem>, vm: VaultViewModel, auth: AuthState, destination: Destination?, busy: Boolean, onSetupStorage: (() -> Unit)? = null) {
    var filter by rememberSaveable { mutableStateOf(TransferFilter.ALL) }
    val visibleTransfers = remember(transfers, filter) { transfers.filter { filter.accepts(it.state) } }
    val backup by vm.backupPrefs.collectAsStateWithLifecycle()
    val automaticBackupIsCurrent = BackupPresentation.enabledForCurrentStorage(backup, auth.accountId, destination?.id)
    val pageScroll = rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(pageScroll)
    LazyColumn(state = pageScroll, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if ((auth.step != AuthStep.READY || destination == null) && onSetupStorage != null) item {
            Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Let’s get your backup ready", style = MaterialTheme.typography.titleMedium)
                    Text(if (auth.step != AuthStep.READY) "Connect your Telegram account to continue." else "Choose a private storage channel to continue.")
                    Button(onClick = onSetupStorage) { Text("Continue setup") }
                }
            }
        }
        item { BackupStatus(vm, transfers, busy) }
        if (automaticBackupIsCurrent) item {
            TextButton(onClick = vm::backupNow, enabled = !busy && !backup.paused, modifier = Modifier.padding(horizontal = 16.dp)) {
                Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Check for new media")
            }
        }
        item { Text("Recent transfers", Modifier.padding(start = 20.dp, top = 16.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        item {
            Row(Modifier.horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransferFilter.entries.forEach { value ->
                    FilterChip(filter == value, { filter = value }, label = { Text(value.label) })
                }
            }
        }
        if (transfers.isEmpty()) item { Text("No recent transfers for this storage", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else if (visibleTransfers.isEmpty()) item { Text("No transfers in this view", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(visibleTransfers, key = { it.id }, contentType = { "transfer" }) { transfer ->
                val state = TransferState.valueOf(transfer.state)
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (transfer.direction == "UPLOAD") Icons.Default.Upload else Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp)); Text(transfer.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            if (state == TransferState.COMPLETED) Icon(Icons.Default.CheckCircle, "Verified completion", tint = MaterialTheme.colorScheme.tertiary)
                        }
                        val fraction = if (transfer.totalBytes > 0) (transfer.transferredBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f) else 0f
                        Text("${transfer.direction.lowercase().replaceFirstChar { it.uppercase() }} Â· ${state.name.lowercase().replaceFirstChar { it.uppercase() }} Â· ${humanSize(transfer.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                        if (state !in TransferRules.terminal) {
                            if (state in setOf(TransferState.PREPARING, TransferState.VERIFYING)) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            Text(if (state == TransferState.QUEUED) "Waiting for network, constraints, or another transfer" else "${(fraction * 100).toInt()}% transferred", style = MaterialTheme.typography.labelSmall)
                        }
                        transfer.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (state == TransferState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state in setOf(TransferState.FAILED, TransferState.CANCELLED)) TextButton(onClick = { vm.retry(transfer.id) }) { Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Retry / reconcile") }
                            if (state !in TransferRules.terminal) TextButton(onClick = { vm.cancel(transfer.id) }) { Text("Cancel") }
                        }
                    }
                }
        }
    }
}


@Composable
private fun BackupControls(
    vm: VaultViewModel,
    auth: AuthState,
    destination: Destination?,
    busy: Boolean,
    backup: BackupPreferences,
    enabled: Boolean,
    pending: Int,
    uploading: Int,
) {
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    var setup by rememberSaveable { mutableStateOf(false) }
    var videos by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val action = BackupPresentation.controlAction(enabled, backup.paused, pending, uploading)
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val notificationsAllowed = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val imagePermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        val hasImageAccess = ContextCompat.checkSelfPermission(context, imagePermission) == PackageManager.PERMISSION_GRANTED ||
            (Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)
        if (!hasImageAccess) {
            vm.message.value = "Allow photo access to review the initial automatic backup. You can choose selected photos in Android's permission dialog."
        } else {
            vm.loadDevicePhotos()
            vm.previewBackup(videos, emptySet())
        }
    }
    if (enabled) {
        ListItem(headlineContent = { Text("Automatic backup") }, supportingContent = { Text(if (backup.paused) "Paused" else "On") },
            trailingContent = { Switch(checked = true, onCheckedChange = { vm.disableBackup() }, enabled = !busy) })
        BackupPauseResumeControl(action, enabled = !busy) { selected ->
            vm.pauseBackup(BackupPresentation.pausedAfter(selected))
        }
    } else {
        ListItem(headlineContent = { Text("Automatic backup") }, supportingContent = { Text("Off") },
            trailingContent = { Switch(checked = false, onCheckedChange = {
                when {
                    auth.step != AuthStep.READY -> vm.message.value = "Connect Telegram before setting up automatic backup."
                    destination == null -> vm.message.value = "Choose your private storage destination before setting up automatic backup."
                    index == null -> vm.message.value = "Finish cloud recovery before setting up automatic backup. Use Rebuild cloud index below."
                    else -> setup = true
                }
            }, enabled = !busy) })
        if (index == null) {
            Text("Choose storage and finish cloud recovery before setup.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (auth.step == AuthStep.READY && destination != null) {
                OutlinedButton(onClick = vm::rebuild, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Rebuild cloud index")
                }
            }
        }
    }
    if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed) {
        Text("Transfer notifications are off.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable notifications") }
    }
    if (setup) AlertDialog(onDismissRequest = { setup = false }, title = { Text("Choose what to back up") }, text = {
        Column {
            Text("Choose whether to include videos. You can review folders and the item count before backup starts.")
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(videos, { videos = it }); Text("Include videos") }
        }
    }, confirmButton = { TextButton(onClick = {
        setup = false
        permissions.launch(buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                if (videos) add(Manifest.permission.READ_MEDIA_VIDEO)
                if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }.toTypedArray())
    }) { Text("Review library") } }, dismissButton = { TextButton(onClick = { setup = false }) { Text("Cancel") } })
    val preview by vm.backupPreview.collectAsStateWithLifecycle()
    preview?.let { p -> AlertDialog(onDismissRequest = { vm.backupPreview.value = null }, title = { Text("Confirm initial backup") }, text = {
        Column(Modifier.verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${p.count} accessible ${if (p.videos) "photos and videos" else "photos"} will be checked. Verified cloud copies are kept; new eligible media can be backed up automatically.")
            if (p.limited) Text("Access is limited. These counts do not cover your entire library.", color = MaterialTheme.colorScheme.error)
            Text("Folders (no selection means all):", fontWeight = FontWeight.SemiBold)
            p.albums.forEach { (album, count) -> Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(album in p.selectedAlbums, onCheckedChange = { vm.previewBackup(p.videos, toggle(p.selectedAlbums, album)) }, enabled = !busy)
                Text("$album · $count")
            } }
            Text("Uploads follow Wi-Fi and charging preferences. Android may schedule large libraries across several batches.")
        }
    }, confirmButton = { TextButton(onClick = vm::enableBackup, enabled = !busy) { Text("Enable automatic backup") } },
        dismissButton = { TextButton(onClick = { vm.backupPreview.value = null }) { Text("Cancel") } }) }
}
@Composable
internal fun BackupStatusSurface(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("backup_status_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun BackupPauseResumeControl(
    action: BackupControlAction?,
    enabled: Boolean = true,
    onAction: (BackupControlAction) -> Unit,
) {
    if (action == null) return
    OutlinedButton(onClick = { onAction(action) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Icon(if (action == BackupControlAction.RESUME) Icons.Default.PlayArrow else Icons.Default.Pause, null)
        Spacer(Modifier.width(8.dp))
        Text(if (action == BackupControlAction.RESUME) "Resume backup" else "Pause backup")
    }
}

@Composable
private fun BackupStatus(vm: VaultViewModel, transfers: List<BackupTransferItem>, busy: Boolean) {
    val counts by vm.backupCounts.collectAsStateWithLifecycle()
    val ambiguousTransfers by vm.ambiguousBackupTransfers.collectAsStateWithLifecycle()
    val speed by vm.backupThroughput.collectAsStateWithLifecycle()
    val activity by vm.backupActivity.collectAsStateWithLifecycle()
    val backup by vm.backupPrefs.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val access by vm.mediaAccess.collectAsStateWithLifecycle()
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    val cooldown by vm.backupCooldown.collectAsStateWithLifecycle()
    val cooldownRaw = cooldown.raw.takeIf { cooldown.accountId == auth.accountId && auth.accountId != 0L }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var confirmAbsentTransfer by remember { mutableStateOf<BackupTransferItem?>(null) }
    var remainingMillis by remember(cooldown.accountId, cooldownRaw) { mutableStateOf(vm.cooldownRemainingMillis(cooldownRaw)) }
    val enabled = BackupPresentation.enabledForCurrentStorage(backup, auth.accountId, destination?.id)
    val discovered = counts.eligible
    val completed = counts.completed.coerceAtMost(discovered)
    val progress = if (discovered > 0) completed.toFloat() / discovered else 0f
    val waitConditions = buildList {
        if (prefs?.wifiOnly != false) add("Wi-Fi")
        if (prefs?.chargingOnly == true) add("charging")
    }.joinToString(" and ")
    val rateLimitedTransfer = transfers.firstOrNull { it.state == "FAILED" && it.error?.contains("wait", ignoreCase = true) == true }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshBackupCooldown(auth.accountId) }
    LaunchedEffect(cooldown.accountId, cooldownRaw, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (cooldownRaw != null && cooldownRaw != "unknown") {
                val remaining = vm.cooldownRemainingMillis(cooldownRaw)
                remainingMillis = remaining
                if (!BackupCooldown.isActive(cooldownRaw, remaining)) {
                    vm.refreshBackupCooldown(cooldown.accountId)
                    break
                }
                kotlinx.coroutines.delay(1_000)
            }
        }
    }
    val cooldownVisible = BackupPresentation.cooldownVisible(cooldown.accountId, auth.accountId, cooldownRaw, remainingMillis)
    val status = when {
        !enabled -> "Automatic backup is off"
        backup.paused -> "Backup is paused"
        cooldownVisible -> "Telegram requested a cooldown"
        counts.failed > 0 -> "Some items need attention"
        activity.contains("Discovering", ignoreCase = true) -> "Checking your library"
        counts.uploading > 0 -> "Backing up your photos"
        counts.pending > 0 -> if (waitConditions.isNotBlank()) "Waiting for $waitConditions or Android scheduling" else "Waiting for network or Android scheduling"
        discovered > 0 && completed >= discovered -> "Backup complete"
        activity.contains("Scan finished", ignoreCase = true) && discovered == 0 -> "No items need backup"
        activity.contains("Scan finished", ignoreCase = true) -> "Backup is up to date"
        activity.contains("No automatic backup scan yet", ignoreCase = true) -> "Ready when you are"
        else -> activity
    }
    val activeTransfer = BackupPresentation.currentUpload(transfers)
    val currentFile = activeTransfer?.let(BackupPresentation::currentFileLabel)
        ?: activity.takeIf { it.startsWith("Backing up ") }
    val currentFileProgress = activeTransfer?.let(BackupPresentation::currentFileProgress)
    BackupStatusSurface {
        Text(status, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
        if (cooldownVisible) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.HourglassTop, null, tint = MaterialTheme.colorScheme.primary)
                Text("Telegram cooldown", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(BackupCooldown.formatCountdown(remainingMillis ?: 0L), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Text(BackupCooldown.cardStatus(cooldownRaw, remainingMillis, backup.paused && enabled, rateLimitedTransfer?.direction?.lowercase())
                ?: "Telegram temporarily limited uploads.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(BackupCooldown.automaticResumeText(cooldownRaw, remainingMillis, enabled, backup.paused && enabled),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (enabled) Text("Backed up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (enabled) Text("$completed / $discovered items", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (enabled && discovered > 0 && !activity.contains("Discovering", ignoreCase = true)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f))
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
        } else if (enabled && counts.uploading > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(modifier = Modifier.weight(1f))
            }
        }
        if (activeTransfer != null) {
            if (currentFileProgress != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Current file", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LinearProgressIndicator(progress = { currentFileProgress }, modifier = Modifier.weight(1f))
                    Text("${(currentFileProgress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (enabled && counts.uploading > 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Transfer rate: ${speed.filesPerMinute} files/min", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BackupPresentation.etaLabel(counts.pending + counts.uploading, speed.filesPerMinute)?.let { eta ->
                    Text("ETA: $eta", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(currentFile ?: if (counts.pending > 0) "Waiting for network, constraints, or Android scheduling" else "No file is uploading",
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        if (enabled) Text(destination?.title.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (enabled && !access.full(backup.videos)) Text("Counts cover only media Android lets TeleVault access.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (index == null) Text("Choose storage and finish recovery before enabling backup.", style = MaterialTheme.typography.bodySmall)
        Text(counts.lastSuccess?.let { "Last backed up ${date(it)}" } ?: "No successful backup yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rateLimitedTransfer != null && !cooldownVisible) Text("${rateLimitedTransfer.error} Review the affected transfer before retrying.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (counts.failed > 0 && enabled && !backup.paused) TextButton(onClick = vm::retryBackups) { Text("Reconcile failed items") }
        if (enabled && !backup.paused) ambiguousTransfers.forEach { transfer ->
            Text("Unconfirmed upload: ${transfer.name}. Telegram may already have accepted it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { confirmAbsentTransfer = transfer }, enabled = !busy) {
                Text("Retry after checking Telegram")
            }
        }
        HorizontalDivider()
        BackupControls(vm, auth, destination, busy, backup, enabled, counts.pending, counts.uploading)
    }
    confirmAbsentTransfer?.let { transfer ->
        AlertDialog(
            onDismissRequest = { confirmAbsentTransfer = null },
            title = { Text("Confirm the upload is absent") },
            text = { Text("Check the approved Telegram storage channel for ${transfer.name}. The earlier upload may have succeeded. Continue only if you confirmed that this file is not in the channel; retrying while it exists can create a duplicate.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirmAbsentTransfer = null
                    transfer.pendingMessageId?.let { vm.retryAmbiguousBackupAfterConfirmedAbsence(transfer.id, it) }
                }) { Text("I checked; retry upload") }
            },
            dismissButton = { TextButton(onClick = { confirmAbsentTransfer = null }) { Text("Cancel") } },
        )
    }
}

private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
private fun toggle(values: Set<String>, key: String) = if (key in values) values - key else values + key
