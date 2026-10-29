package com.allen.televault.feature.collections

import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.rememberAsyncImagePainter
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.feature.photos.createMediaDeleteRequest
import com.allen.televault.data.local.BinnedMediaEntity
import com.allen.televault.data.local.PermanentDeleteResult
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.photos.PhotosThumbnailState
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BinDetailView(
    items: List<BinnedMediaEntity>,
    vm: VaultViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val indexedFiles by vm.files.collectAsStateWithLifecycle()
    val filesByKey = remember(indexedFiles) { indexedFiles.associateBy { it.key } }
    val displayItems = remember(items, filesByKey) {
        items.map { entity ->
            GalleryItem(
                key = entity.mediaKey,
                name = entity.name,
                uri = entity.deviceUri,
                createdAt = entity.createdAt,
                isVideo = entity.isVideo,
                status = "In Bin",
                cloud = entity.cloudKey?.let(filesByKey::get),
                deviceUri = entity.deviceUri,
                size = entity.size,
            )
        }
    }
    val gridState = rememberLazyGridState()
    ThumbnailWindowEffect("bin", displayItems, gridState, vm)
    val selectedKeys = remember { mutableStateListOf<String>() }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmCloud by remember { mutableStateOf(false) }
    var pendingPlan by remember { mutableStateOf<PermanentDeleteResult?>(null) }
    var pendingDeleteCloud by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val plan = pendingPlan
        val deleteCloud = pendingDeleteCloud
        pendingPlan = null
        pendingDeleteCloud = false
        if (plan != null) vm.finishPermanentDelete(plan, deleteCloud = deleteCloud, localApproved = result.resultCode == Activity.RESULT_OK)
        selectedKeys.clear()
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text("Bin", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${items.size} ${if (items.size == 1) "item" else "items"} · kept until you delete", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to collections") }
            },
            actions = {
                if (selectedKeys.isNotEmpty()) {
                    TextButton(onClick = {
                        vm.restoreFromBin(selectedKeys.toList())
                        selectedKeys.clear()
                    }) { Text("Restore") }
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
                }
            }
        )
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(32.dp)) {
                    Icon(Icons.Default.Delete, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Bin is empty", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Items you remove from Photos stay here until you restore or permanently delete them. They are never removed automatically.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(110.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                items(displayItems, key = { it.key }) { item ->
                    val isSelected = item.key in selectedKeys
                    val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                    val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(PhotosThumbnailState.UiState()) })
                    Box(
                        Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainer).combinedClickable(
                            onClick = { if (isSelected) selectedKeys.remove(item.key) else selectedKeys.add(item.key) },
                            onLongClick = { if (isSelected) selectedKeys.remove(item.key) else selectedKeys.add(item.key) },
                        )
                    ) {
                        val image = item.deviceUri ?: thumbnail.path
                        if (image != null) {
                            Image(rememberAsyncImagePainter(image), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image, null, Modifier.align(Alignment.Center).size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isSelected) {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)))
                            Surface(Modifier.align(Alignment.TopEnd).padding(7.dp), shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary) {
                                Icon(Icons.Default.Check, "Selected", Modifier.padding(4.dp).size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        val selected = items.filter { it.mediaKey in selectedKeys }
        val localCount = selected.count { it.deviceUri != null }
        val cloudCount = selected.count { !it.cloudKey.isNullOrBlank() }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Permanently delete ${selected.size} ${if (selected.size == 1) "item" else "items"}?") },
            text = { Text("This removes ${selected.size} from the Bin. Local copies to delete: $localCount. Telegram copies present: $cloudCount. Moving to the Bin did not delete these copies.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        val plan = vm.planPermanentDelete(selected.map { it.mediaKey })
                        pendingPlan = plan
                        if (plan.cloudFiles.isNotEmpty() || plan.preservedCloud > 0) confirmCloud = true
                        else if (plan.localUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                            pendingDeleteCloud = false
                            deleteConsent.launch(IntentSenderRequest.Builder(createMediaDeleteRequest(context, plan.localUris).intentSender).build())
                        } else {
                            vm.finishPermanentDelete(plan, deleteCloud = false, localApproved = plan.localUris.isEmpty())
                            pendingPlan = null
                            selectedKeys.clear()
                        }
                    }
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
    if (confirmCloud) {
        val plan = pendingPlan
        if (plan != null) {
            AlertDialog(
                onDismissRequest = { confirmCloud = false; pendingPlan = null },
                title = { Text("Delete Telegram copies?") },
                text = {
                    Text("This can permanently delete ${plan.cloudFiles.size} Telegram ${if (plan.cloudFiles.size == 1) "message" else "messages"} from your private channel. ${if (plan.preservedCloud > 0) "${plan.preservedCloud} shared cloud copies will be kept. " else ""}Local files requested: ${plan.localUris.size}.")
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmCloud = false
                        pendingDeleteCloud = true
                        if (plan.localUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                            deleteConsent.launch(IntentSenderRequest.Builder(createMediaDeleteRequest(context, plan.localUris).intentSender).build())
                        } else {
                            pendingPlan = null
                            vm.finishPermanentDelete(plan, deleteCloud = true, localApproved = plan.localUris.isEmpty())
                            selectedKeys.clear()
                        }
                    }) { Text("Delete Telegram copies") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        confirmCloud = false
                        pendingDeleteCloud = false
                        if (plan.localUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                            deleteConsent.launch(IntentSenderRequest.Builder(createMediaDeleteRequest(context, plan.localUris).intentSender).build())
                        } else {
                            pendingPlan = null
                            vm.finishPermanentDelete(plan, deleteCloud = false, localApproved = plan.localUris.isEmpty())
                            selectedKeys.clear()
                        }
                    }) { Text("Keep Telegram copies") }
                },
            )
        }
    }
}
