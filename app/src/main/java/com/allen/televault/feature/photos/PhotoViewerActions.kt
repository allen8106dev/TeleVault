package com.allen.televault.feature.photos

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** The same working actions as gallery selection, scoped to the currently displayed item. */
@Composable
internal fun PhotoViewerActions(
    item: GalleryItem, photo: DevicePhoto?, vm: VaultViewModel, onDismiss: () -> Unit, onEdit: () -> Unit,
    onBackup: (String) -> Unit, onDownload: (CloudFileEntity) -> Unit, shareRequest: Int,
    shareTarget: android.content.ComponentName?, onShared: () -> Unit,
) {
    var more by remember { mutableStateOf(false) }
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val index by vm.filesSnapshot.collectAsStateWithLifecycle()
    val freeSpace by vm.freeSpace.collectAsStateWithLifecycle()
    val account = auth.accountId
    val chat = destination?.id
    val catalog = index
    val resolved by produceState<CloudFileEntity?>(null, item.cloud, catalog, account, chat) {
        value = null
        val expected = item.cloud ?: return@produceState
        if (chat == null || !catalog.loadedFor(account, chat)) return@produceState
        value = withContext(Dispatchers.Default) {
            catalog.items.firstOrNull { it.key == expected.key && it.accountId == account && it.chatId == chat &&
                it.id == expected.id && it.sha256 == expected.sha256 }
        }
    }
    val cloud = resolved?.takeIf { it.accountId == account && it.chatId == chat }
    val freeUpEnabled by produceState(false, more, photo, cloud, auth, index.loaded) {
        value = more && vm.canOfferFreeUpSpace(photo, cloud)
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
                send.clipData = ClipData.newRawUri("Shared media", uri)
                if (target != null) send.component = target
                context.startActivity(if (target == null) Intent.createChooser(send, "Share") else send)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { actionError = error.message ?: "Could not share this item." }
            finally { sharing = false }
        }
    }
    LaunchedEffect(shareRequest, available) {
        if (shareRequest > 0 && available) { share(shareTarget); onShared() }
    }
    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.9f))))
        .padding(start = 6.dp, end = 6.dp, top = 18.dp, bottom = 6.dp)) {
        ViewerAction(Icons.Default.Share, "Share", available && !sharing) { share() }
        ViewerAction(Icons.Default.Edit, "Edit", available, onEdit)
        ViewerAction(Icons.Default.AddToPhotos, "Add to album", available) { addToAlbum = true }
        Box(Modifier.weight(1f)) {
            Row { ViewerAction(Icons.Default.MoreHoriz, "More", available) { more = true } }
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                if (item.deviceUri != null && item.cloud == null)
                    DropdownMenuItem(text = { Text("Back up") }, leadingIcon = { Icon(Icons.Default.CloudUpload, null) },
                        onClick = { more = false; onBackup(item.deviceUri) })
                if (cloud != null && item.deviceUri == null) {
                    DropdownMenuItem(text = { Text("Download") }, leadingIcon = { Icon(Icons.Default.Download, null) },
                        onClick = { more = false; vm.download(cloud) })
                    DropdownMenuItem(text = { Text("File details") }, leadingIcon = { Icon(Icons.Default.Info, null) },
                        onClick = { more = false; onDownload(cloud) })
                }
                if (freeUpEnabled && !freeSpace.scanning && photo != null)
                    DropdownMenuItem(text = { Text("Free up space") }, leadingIcon = { Icon(Icons.Default.CleaningServices, null) },
                        onClick = {
                            more = false
                            vm.scanFreeUpSpace(index.items, listOf(photo))
                            reviewFreeSpace = true
                        })
                DropdownMenuItem(text = { Text("Move to Bin") }, leadingIcon = { Icon(Icons.Default.DeleteOutline, null) },
                    onClick = {
                        more = false
                        vm.moveToBin(listOf(BinnedMediaEntity(UUID.randomUUID().toString(), auth.accountId,
                            destination?.id ?: 0L, item.key, item.deviceUri, cloud?.key, item.name,
                            photo?.mimeType ?: cloud?.mimeType ?: if (item.isVideo) "video/*" else "image/*",
                            item.size, item.createdAt, item.isVideo)))
                        onDismiss()
                    })
            }
        }
    }
    if (addToAlbum) AddToAlbumSelectionDialog(vm.albums.collectAsStateWithLifecycle().value,
        onDismiss = { addToAlbum = false },
        onSelectAlbum = { id -> addToAlbum = false; vm.addItemsToAlbum(id, listOf(albumItem(id))) },
        onCreateNewAlbum = { addToAlbum = false; createAlbum = true })
    if (createAlbum) CreateOrRenameAlbumDialog(initialName = "", isRename = false,
        onDismiss = { createAlbum = false },
        onConfirm = { name -> createAlbum = false; vm.createAlbum(name, listOf(albumItem(""))) })
    if (reviewFreeSpace) GalleryFreeSpaceReview(vm, true, onDismiss = { reviewFreeSpace = false },
        onOperationFinished = { reviewFreeSpace = false; onDismiss() })
    actionError?.let { error -> AlertDialog(onDismissRequest = { actionError = null },
        title = { Text("Could not share") }, text = { Text(error) },
        confirmButton = { TextButton(onClick = { actionError = null }) { Text("Done") } }) }
}

@Composable
private fun RowScope.ViewerAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val tint = Color.White.copy(alpha = if (enabled) 1f else .45f)
    Column(Modifier.weight(1f).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, null, tint = tint)
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
