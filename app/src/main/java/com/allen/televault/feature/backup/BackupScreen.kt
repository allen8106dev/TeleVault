package com.allen.televault.feature.backup

import android.Manifest
import android.os.Build
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
    var history by rememberSaveable(auth.accountId, destination?.id) { mutableStateOf(false) }
    val visibleTransfers = remember(transfers, filter, history) {
        if (!history) emptyList() else if (filter == TransferFilter.ALL) transfers else transfers.filter { filter.accepts(it.state) }
    }
    val pageScroll = rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(pageScroll)
    LazyColumn(state = pageScroll, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { BackupStatus(vm, busy, onSetupStorage) }
        if (transfers.isEmpty()) return@LazyColumn
        item {
            ListItem(
                modifier = Modifier.clickable { history = !history }.padding(horizontal = 4.dp),
                headlineContent = { Text("Transfers", fontWeight = FontWeight.SemiBold) },
                leadingContent = { Icon(Icons.Default.History, null) },
                trailingContent = {
                    Icon(if (history) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        if (history) "Hide transfers" else "Show transfers")
                },
            )
        }
        if (!history) return@LazyColumn
        item {
            Row(Modifier.horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransferFilter.entries.forEach { value ->
                    FilterChip(
                        selected = filter == value,
                        onClick = { filter = value },
                        label = { Text(value.label) },
                        leadingIcon = if (filter == value) {
                            { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }
                        } else null,
                    )
                }
            }
        }
        if (visibleTransfers.isEmpty()) item { Text("No transfers in this view", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(visibleTransfers, key = { it.id }, contentType = { "transfer" }) { transfer ->
                val state = TransferState.valueOf(transfer.state)
                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (transfer.direction == "UPLOAD") Icons.Default.Upload else Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp)); Text(transfer.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            if (state == TransferState.COMPLETED) Icon(Icons.Default.CheckCircle, "Verified completion", tint = MaterialTheme.colorScheme.tertiary)
                        }
                        val fraction = if (transfer.totalBytes > 0) (transfer.transferredBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f) else 0f
                        Text("${transfer.direction.lowercase().replaceFirstChar { it.uppercase() }} \u00b7 ${state.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} \u00b7 ${humanSize(transfer.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                        if (state !in TransferRules.terminal) {
                            if (state in setOf(TransferState.PREPARING, TransferState.VERIFYING)) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            Text(if (state == TransferState.QUEUED) "Waiting to start" else "${(fraction * 100).toInt()}% transferred", style = MaterialTheme.typography.labelSmall)
                        }
                        transfer.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (state == TransferState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state in setOf(TransferState.FAILED, TransferState.CANCELLED)) TextButton(onClick = { vm.retry(transfer.id) }) { Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (transfer.pendingMessageId == null) "Retry" else "Check upload") }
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
    enabled: Boolean,
    onSetupStorage: (() -> Unit)?,
) {
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    var setup by rememberSaveable { mutableStateOf(false) }
    var videos by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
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
    val toggleBackup: (Boolean) -> Unit = { turnOn ->
        when {
            !turnOn -> vm.disableBackup()
            auth.step != AuthStep.READY || destination == null -> onSetupStorage?.invoke()
                ?: run { vm.message.value = "Connect Telegram and choose storage in Settings." }
            index == null -> vm.rebuild()
            else -> setup = true
        }
    }
    Row(Modifier.fillMaxWidth().toggleable(enabled, enabled = !busy, role = Role.Switch,
        onValueChange = toggleBackup), verticalAlignment = Alignment.CenterVertically) {
        Text("Automatic backup", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Switch(checked = enabled, onCheckedChange = null, enabled = !busy)
    }
    if (setup) AlertDialog(onDismissRequest = { setup = false }, title = { Text("Choose what to back up") }, text = {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(videos, role = Role.Checkbox) { videos = it },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Checkbox(videos, null)
                Text("Include videos")
            }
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
            Text("${p.count} ${if (p.videos) "photos and videos" else "photos"}. Only new items will upload.")
            if (p.limited) Text("Access is limited. These counts do not cover your entire library.", color = MaterialTheme.colorScheme.error)
            Text("Folders (all by default)", fontWeight = FontWeight.SemiBold)
            p.albums.forEach { (album, count) -> Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(album in p.selectedAlbums, onCheckedChange = { vm.previewBackup(p.videos, toggle(p.selectedAlbums, album)) }, enabled = !busy)
                Text("$album · $count")
            } }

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
    TextButton(onClick = { onAction(action) }, enabled = enabled) {
        Icon(if (action == BackupControlAction.RESUME) Icons.Default.PlayArrow else Icons.Default.Pause, null)
        Spacer(Modifier.width(8.dp))
        Text(if (action == BackupControlAction.RESUME) "Resume backup" else "Pause backup")
    }
}

@Composable
private fun BackupStatus(vm: VaultViewModel, busy: Boolean, onSetupStorage: (() -> Unit)?) {
    val counts by vm.backupCounts.collectAsStateWithLifecycle()
    val ambiguousTransfers by vm.ambiguousBackupTransfers.collectAsStateWithLifecycle()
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
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.refreshMediaAccess()
        vm.refreshBackupCooldown(auth.accountId)
    }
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
    val checking = activity.startsWith("Discovering") || activity.startsWith("Discovery:")
    val needsStorage = auth.step != AuthStep.READY || destination == null
    val needsSync = !needsStorage && index == null
    val status = when {
        needsStorage -> "Automatic backup is off"
        needsSync -> "Sync your library to start"
        !enabled -> "Automatic backup is off"
        backup.paused -> "Paused"
        cooldownVisible -> if (cooldownRaw == "unknown") "Waiting for Telegram"
            else "Resuming in ${BackupCooldown.formatCountdown(remainingMillis ?: 0L)}"
        !access.any -> "Photo access needed"
        else -> BackupPresentation.libraryStatus(counts, activity, waitConditions, access.full(backup.videos))
    }
    val action = if (enabled && backup.paused) BackupControlAction.RESUME else
        BackupPresentation.controlAction(enabled, backup.paused, counts.pending, counts.uploading)
    BackupStatusSurface {
        val context = LocalContext.current
        BackupControls(vm, auth, destination, busy, enabled, onSetupStorage)
        Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (checking && enabled && !needsSync && !backup.paused && !cooldownVisible && access.any && counts.failed == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(counts.lastSuccess?.let { "Last backup  \u00b7  ${date(it)}" } ?: "No backups yet",
                Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                needsStorage && onSetupStorage != null -> TextButton(onClick = onSetupStorage, enabled = !busy) { Text("Set up") }
                needsSync -> TextButton(onClick = vm::rebuild, enabled = !busy) { Text("Sync library") }
                enabled && !access.any -> TextButton(onClick = {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", context.packageName, null)))
                }) { Text("Allow access") }
                enabled && status == "Backup interrupted" -> TextButton(onClick = vm::backupNow, enabled = !busy) { Text("Try again") }
                else -> BackupPauseResumeControl(action, enabled = !busy) { vm.pauseBackup(BackupPresentation.pausedAfter(it)) }
            }
        }
        if (counts.failed > 0 && enabled && !backup.paused) TextButton(onClick = vm::retryBackups, enabled = !busy) { Text("Retry failed uploads") }
        if (enabled && !backup.paused) ambiguousTransfers.forEach { transfer ->
            Text("Unconfirmed upload: ${transfer.name}. Telegram may already have accepted it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { confirmAbsentTransfer = transfer }, enabled = !busy) {
                Text("Retry after checking Telegram")
            }
        }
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
