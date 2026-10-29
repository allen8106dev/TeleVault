package com.allen.televault.feature.photos

import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.navigation.compose.*
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.VaultViewModel
import java.io.File

@Composable
internal fun FreeUpSpaceScreen(vm: VaultViewModel, auth: AuthState, destination: Destination?) {
    val context = LocalContext.current
    val state by vm.freeSpace.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        scope.launch { vm.finishFreeUpDeletion(result.resultCode == Activity.RESULT_OK) }
    }
    DisposableEffect(Unit) { onDispose { vm.cancelFreeUpScan() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Free up space", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Choose device originals in Photos and tap Free up space. Only selected items are verified; items without sufficient upload and live-message evidence stay on this device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (Build.VERSION.SDK_INT < 30) Text("Removal is unavailable on this Android version. Your local files will be kept.", color = MaterialTheme.colorScheme.error)
        if (state.scanning) {
            LinearProgressIndicator(progress = { if (state.total > 0) state.scanned.toFloat() / state.total else 0f }, Modifier.fillMaxWidth())
            Text("Checking ${state.scanned} of ${state.total} photos and videos…")
            TextButton(onClick = vm::cancelFreeUpScan) { Text("Cancel scan") }
        } else if (state.total == 0 && state.result == null) {
            Text("Select device originals on the Photos page to verify only those items.")
        } else {
            Text("${state.eligible.size} verified eligible · estimated ${humanSize(state.eligible.sumOf { it.photo.size })}",
                style = MaterialTheme.typography.titleSmall)
            Text("${state.skipped} skipped after verification checks:", style = MaterialTheme.typography.bodySmall)
            state.skipReasons.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                Text("$count · ${reason.userLabel}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Only selected local originals are removed. Their Telegram copies are retained. Cloud-only media may need downloading again and local originals may no longer be available to other gallery apps offline. Estimated bytes may differ from actual storage recovered.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.eligible.take(100).forEach { item ->
                val checked = item.photo.uri in state.selectedUris
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = { vm.toggleFreeUpSelection(item.photo.uri) })
                    Column(Modifier.weight(1f)) {
                        Text(item.photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${humanSize(item.photo.size)} · verified cloud copy", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (state.eligible.size > 100) Text("Deletion consent is requested in batches of up to 100 items.", style = MaterialTheme.typography.bodySmall)
            if (state.eligible.isNotEmpty()) {
                Button(onClick = { confirm = true }, enabled = state.selectedUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30,
                    modifier = Modifier.fillMaxWidth()) { Text("Review ${state.selectedUris.size} selected") }
            } else Text("Nothing is currently safe to remove. Files without fresh cloud proof will stay on this device.")
            state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove selected local originals?") },
        text = { Text("TeleVault will recheck each selected file before asking Android to permanently delete it. Only local originals are selected; Telegram cloud copies remain. Android will show its own confirmation. If you cancel, no deletion is counted.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            scope.launch {
                try {
                    val uris = vm.prepareFreeUpDeletion()
                    if (Build.VERSION.SDK_INT >= 30) {
                        val request = createMediaDeleteRequest(context, uris)
                        deleteConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    } else error("Android deletion consent is unavailable on this version.")
                } catch (error: Exception) { vm.message.value = error.message ?: "Selected items were left untouched." }
            }
        }) { Text("Continue to Android") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@RequiresApi(30)
internal fun createMediaDeleteRequest(context: android.content.Context, uris: List<String>): android.app.PendingIntent {
    return MediaStore.createDeleteRequest(context.contentResolver, uris.map(Uri::parse))
}
