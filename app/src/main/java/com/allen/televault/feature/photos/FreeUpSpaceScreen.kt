package com.allen.televault.feature.photos

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.VaultViewModel
import kotlinx.coroutines.launch

@Composable
internal fun FreeUpSpaceScreen(vm: VaultViewModel, auth: AuthState, destination: Destination?) {
    val state by vm.freeSpace.collectAsStateWithLifecycle()
    val deletion = rememberFreeUpSpaceDeletionController(vm)
    var showPreview by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { vm.cancelFreeUpScan() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Free up space", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Remove local originals after their Telegram copies are verified. Unverified items stay on your device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (Build.VERSION.SDK_INT < 30) {
            Text("Removal is unavailable on this Android version. Your local files will be kept.", color = MaterialTheme.colorScheme.error)
        } else if (state.scanning) {
            LinearProgressIndicator(progress = { if (state.total > 0) state.scanned.toFloat() / state.total else 0f }, Modifier.fillMaxWidth())
            Text("Checking ${state.scanned} of ${state.total} items…")
            TextButton(onClick = vm::cancelFreeUpScan) { Text("Cancel") }
        } else if (state.total == 0 && state.result == null) {
            Text("Select device media in Photos and tap Free up space.")
        } else {
            val selected = state.eligible.filter { it.photo.uri in state.selectedUris }
            Text("${selected.size} ready · ${humanSize(selected.sumOf { it.photo.size })}", style = MaterialTheme.typography.titleSmall)
            if (selected.isEmpty()) Text("No items are ready to remove.", style = MaterialTheme.typography.bodySmall)
            if (state.skipped > 0) Text("${state.skipped} items could not be verified and will stay on your device.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { showPreview = !showPreview }, enabled = selected.isNotEmpty()) {
                Text(if (showPreview) "Hide media" else "View media")
            }
            if (showPreview && selected.isNotEmpty()) FreeUpMediaGrid(selected, Modifier.fillMaxWidth().height(360.dp))
            deletion.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            state.result?.takeUnless { it == "Analysis complete." }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (selected.isNotEmpty()) {
                Button(onClick = deletion.start, enabled = !deletion.preparing,
                    modifier = Modifier.fillMaxWidth()) {
                    if (deletion.preparing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Free up ${selected.size} items")
                }
            }
        }
    }
}

internal data class FreeUpDeletionController(
    val preparing: Boolean,
    val error: String?,
    val start: () -> Unit,
)

/** Rechecks and submits every eligible item, continuing in platform-sized consent batches. */
@Composable
internal fun rememberFreeUpSpaceDeletionController(
    vm: VaultViewModel,
    onFinished: () -> Unit = {},
): FreeUpDeletionController {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    lateinit var launchNextBatch: () -> Unit

    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        scope.launch {
            try {
                val approved = result.resultCode == Activity.RESULT_OK
                vm.finishFreeUpDeletion(approved)
                if (approved && vm.freeSpace.value.selectedUris.isNotEmpty()) launchNextBatch()
                else {
                    preparing = false
                    onFinished()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                preparing = false
                error = "Some items were left untouched. Try again."
            }
        }
    }

    launchNextBatch = {
        scope.launch {
            try {
                if (Build.VERSION.SDK_INT < 30) {
                    preparing = false
                    error = "Removal is unavailable on this Android version."
                    return@launch
                }
                val uris = vm.prepareFreeUpDeletion()
                val request = createMediaDeleteRequest(context, uris)
                deleteConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                preparing = false
                error = "Items were left untouched. Try again."
            }
        }
    }

    return FreeUpDeletionController(preparing, error) {
        if (!preparing) {
            preparing = true
            error = null
            launchNextBatch()
        }
    }
}

@Composable
internal fun FreeUpMediaGrid(items: List<VaultViewModel.FreeSpaceItem>, modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(items, key = { it.photo.uri }) { item ->
            val photo = item.photo
            val galleryItem = remember(photo) {
                GalleryItem(
                    key = photo.uri,
                    name = photo.name,
                    uri = photo.uri,
                    createdAt = photo.createdAt,
                    isVideo = photo.mimeType.startsWith("video/"),
                    status = "On device",
                    deviceUri = photo.uri,
                    size = photo.size,
                    mimeType = photo.mimeType,
                    devicePhoto = photo,
                )
            }
            AsyncImage(
                model = galleryThumbnailModel(galleryItem, photo.uri),
                contentDescription = photo.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)),
            )
        }
    }
}

@RequiresApi(30)
internal fun createMediaDeleteRequest(context: android.content.Context, uris: List<String>): android.app.PendingIntent {
    return MediaStore.createDeleteRequest(context.contentResolver, uris.map(Uri::parse))
}
