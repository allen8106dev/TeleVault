package com.allen.televault.feature.files

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.home.readyPathFor
import com.allen.televault.feature.photos.playbackTime

@Composable
internal fun AudioPlayerDialog(file: CloudFileEntity, vm: VaultViewModel, onDismiss: () -> Unit,
    onDownload: (CloudFileEntity) -> Unit) {
    val application = LocalContext.current.applicationContext as Application
    // Scope playback to this open dialog, including its errors, speed and pending work.
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    val model: AudioPlayerViewModel = viewModel(viewModelStoreOwner = owner,
        factory = ViewModelProvider.AndroidViewModelFactory.getInstance(application))
    val state by model.state.collectAsStateWithLifecycle()
    val viewing by vm.viewing.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val currentScope = auth.accountId == file.accountId && destination?.id == file.chatId
    val path = if (currentScope) viewing.readyPathFor(file.key) else null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(file.key, currentScope) {
        if (currentScope) vm.openMedia(file)
        else { model.close(); vm.closeMedia(); onDismiss() }
    }
    LaunchedEffect(path) { if (path != null) model.prepare(path) else model.close() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) model.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(vm) {
        onDispose {
            // Release the decoder before releasing the verified cache lease.
            owner.viewModelStore.clear()
            vm.closeMedia()
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(Icons.Default.MusicNote, null, Modifier.padding(11.dp).size(24.dp))
                    }
                    Text(file.name, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    IconButton(onClick = { model.close(); onDownload(file) }) { Icon(Icons.Default.MoreVert, "Audio details and download") }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close audio player") }
                }
                val downloadError = viewing.takeIf { it.key == file.key }?.error
                when {
                    downloadError != null -> {
                        Text(downloadError, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { vm.openMedia(file) }) { Text("Retry download") }
                    }
                    path == null -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = { model.close(); vm.cancelMedia() }) { Text("Cancel download") }
                    }
                    state.error != null -> {
                        Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { model.prepare(path) }) { Text("Retry playback") }
                    }
                    else -> {
                        if (state.buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
                        var scrub by remember(path) { mutableStateOf<Float?>(null) }
                        Slider(value = scrub ?: state.positionMs.toFloat().coerceIn(0f, state.durationMs.toFloat().coerceAtLeast(1f)),
                            onValueChange = { scrub = it },
                            onValueChangeFinished = { scrub?.let { model.seek(it.toLong()) }; scrub = null },
                            valueRange = 0f..state.durationMs.toFloat().coerceAtLeast(1f),
                            enabled = state.ready && state.durationMs > 0,
                            modifier = Modifier.semantics { contentDescription = "Audio position" })
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(playbackTime(scrub?.toLong() ?: state.positionMs), style = MaterialTheme.typography.labelMedium)
                            Text(playbackTime(state.durationMs), style = MaterialTheme.typography.labelMedium)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { model.skip(-10_000) }, enabled = state.ready && state.durationMs > 0) {
                                Icon(Icons.Default.Replay10, "Back 10 seconds")
                            }
                            FilledIconButton(onClick = model::toggle, enabled = state.ready, modifier = Modifier.size(64.dp)) {
                                Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    if (state.playing) "Pause audio" else if (state.ended) "Replay audio" else "Play audio")
                            }
                            IconButton(onClick = { model.skip(10_000) }, enabled = state.ready && state.durationMs > 0) {
                                Icon(Icons.Default.Forward10, "Forward 10 seconds")
                            }
                        }
                        var speeds by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { speeds = true }, enabled = state.ready) { Text("${state.speed.toString().removeSuffix(".0")}\u00d7") }
                            DropdownMenu(speeds, { speeds = false }) {
                                listOf(.75f, 1f, 1.25f, 1.5f, 2f).forEach { speed ->
                                    DropdownMenuItem(text = { Text("${speed.toString().removeSuffix(".0")}\u00d7") }, onClick = { model.speed(speed); speeds = false })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
