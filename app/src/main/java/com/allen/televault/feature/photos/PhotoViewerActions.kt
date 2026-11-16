package com.allen.televault.feature.photos

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.feature.collections.AddToAlbumSelectionDialog
import com.allen.televault.feature.collections.CreateOrRenameAlbumDialog
import com.allen.televault.feature.home.VaultViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/** The same working actions as gallery selection, scoped to the currently displayed item. */
@Composable
internal fun PhotoViewerActions(item: GalleryItem, photo: DevicePhoto?, vm: VaultViewModel, onDismiss: () -> Unit, onEdit: (() -> Unit)? = null, shareRequest: Int = 0, shareTarget: android.content.ComponentName? = null) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val index by vm.filesSnapshot.collectAsStateWithLifecycle()
    val transfers by vm.galleryTransfers.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val freeSpace by vm.freeSpace.collectAsStateWithLifecycle()
    val refreshFailed by vm.mediaIndexRefreshFailed.collectAsStateWithLifecycle()
    val cloud = remember(item.cloud?.key, index, auth.accountId, destination?.id) {
        index.items.firstOrNull { it.key == item.cloud?.key && it.accountId == auth.accountId && it.chatId == destination?.id }
    }
    val freeUpEnabled by produceState(false, photo, cloud, auth, index.loaded, transfers, refreshFailed) {
        value = false
        value = vm.canOfferFreeUpSpace(photo, cloud)
    }
    val available = item.deviceUri != null || cloud != null
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var sharing by remember(item.key) { mutableStateOf(false) }
    var addToAlbum by remember(item.key) { mutableStateOf(false) }
    var createAlbum by remember(item.key) { mutableStateOf(false) }
    var reviewFreeSpace by remember(item.key) { mutableStateOf(false) }
    var actionError by remember(item.key) { mutableStateOf<String?>(null) }
    fun albumItem(albumId: String) = AlbumItemEntity(UUID.randomUUID().toString(), albumId, item.key, item.deviceUri, cloud?.key)

    fun share(target: android.content.ComponentName? = null) {
        if (sharing || !available) return

        sharing = true
        scope.launch {
            try {
                val uri = item.deviceUri?.toUri() ?: cloud?.let { vm.prepareShareUri(it) }
                    ?: error("This item is unavailable to share.")
                val send = Intent(Intent.ACTION_SEND)
                    .setType(photo?.mimeType ?: cloud?.mimeType ?: if (item.isVideo) "video/*" else "image/*")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newUri(context.contentResolver, "Shared media", uri)
                if (target != null) send.component = target
                context.startActivity(if (target == null) Intent.createChooser(send, "Share") else send)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { actionError = error.message ?: "Could not share this item." }
            finally { sharing = false }
        }
    }
    LaunchedEffect(shareRequest) { if (shareRequest > 0) share(shareTarget) }

    MaterialTheme(colorScheme = darkColorScheme()) {
      Surface {
        MediaActionButtons(
            addEnabled = available,
            freeUpEnabled = freeUpEnabled && !freeSpace.scanning,
            binEnabled = available,
            downloadEnabled = cloud != null && item.deviceUri == null,
            shareEnabled = available && !sharing,
            onAddToAlbum = { addToAlbum = true },
            onFreeUpSpace = {
                if (freeUpEnabled && photo != null) {
                    vm.scanFreeUpSpace(index.items, listOf(photo))
                    reviewFreeSpace = true
                }
            },
            onBin = {
                vm.moveToBin(listOf(BinnedMediaEntity(UUID.randomUUID().toString(), auth.accountId,
                    destination?.id ?: 0L, item.key, item.deviceUri, cloud?.key, item.name,
                    photo?.mimeType ?: cloud?.mimeType ?: if (item.isVideo) "video/*" else "image/*",
                    item.size, item.createdAt, item.isVideo)))
                onDismiss()
            },
            onDownload = { cloud?.let(vm::download) },
            onShare = { share() },
            onEdit = onEdit,
        )
      }
    }
    if (addToAlbum) AddToAlbumSelectionDialog(albums,
        onDismiss = { addToAlbum = false },
        onSelectAlbum = { id -> addToAlbum = false; vm.addItemsToAlbum(id, listOf(albumItem(id))) },
        onCreateNewAlbum = { addToAlbum = false; createAlbum = true })
    if (createAlbum) CreateOrRenameAlbumDialog(initialName = "", isRename = false,
        onDismiss = { createAlbum = false },
        onConfirm = { name -> createAlbum = false; vm.createAlbum(name, listOf(albumItem(""))) })
    GalleryFreeSpaceReview(vm, reviewFreeSpace, onDismiss = { reviewFreeSpace = false },
        onOperationFinished = { reviewFreeSpace = false; onDismiss() })
    actionError?.let { error -> AlertDialog(onDismissRequest = { actionError = null },
        title = { Text("Could not share") }, text = { Text(error) },
        confirmButton = { TextButton(onClick = { actionError = null }) { Text("Done") } }) }
}
