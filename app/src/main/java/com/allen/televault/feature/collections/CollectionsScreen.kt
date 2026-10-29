package com.allen.televault.feature.collections

import android.app.Activity
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.data.local.AlbumEntity
import com.allen.televault.data.local.AlbumItemEntity
import com.allen.televault.data.local.AlbumWithCount
import com.allen.televault.feature.home.VaultViewModel
import kotlinx.coroutines.flow.filter

@Composable
internal fun CollectionsScreen(
    vm: VaultViewModel,
    albums: List<AlbumWithCount>,
    totalMediaCount: Int,
    cloudMediaCount: Int,
    deviceMediaCount: Int,
    binnedCount: Int,
    galleryItems: List<GalleryItem>,
    onSelectCategory: (source: String) -> Unit,
    onOpenViewer: (GalleryItem) -> Unit,
    onBackToPhotos: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    var showBin by rememberSaveable { mutableStateOf(false) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var albumToRename by remember { mutableStateOf<AlbumEntity?>(null) }
    var albumToDelete by remember { mutableStateOf<AlbumWithCount?>(null) }
    var showAddPhotosForAlbum by remember { mutableStateOf<String?>(null) }
    val binnedMedia by vm.binnedMedia.collectAsStateWithLifecycle()

    val selectedAlbumWithCount = remember(albums, selectedAlbumId) {
        albums.firstOrNull { it.album.id == selectedAlbumId }
    }

    // System Back closes an open album or Bin detail view, returning to the collections list.
    androidx.activity.compose.BackHandler(enabled = showBin || selectedAlbumWithCount != null) {
        if (showBin) showBin = false else selectedAlbumId = null
    }
    if (showBin) {
        BinDetailView(
            items = binnedMedia,
            vm = vm,
            onBack = { showBin = false },
            modifier = modifier,
        )
    } else if (selectedAlbumWithCount != null) {
        val albumItemsFlow = remember(selectedAlbumWithCount.album.id) {
            vm.albumItems(selectedAlbumWithCount.album.id)
        }
        val albumItems by albumItemsFlow.collectAsStateWithLifecycle(emptyList())

        AlbumDetailView(
            albumWithCount = selectedAlbumWithCount,
            albumItems = albumItems,
            galleryItems = galleryItems,
            vm = vm,
            onBack = { selectedAlbumId = null },
            onOpenViewer = onOpenViewer,
            onAddPhotos = { showAddPhotosForAlbum = selectedAlbumWithCount.album.id },
            onRename = { albumToRename = selectedAlbumWithCount.album },
            onDelete = { albumToDelete = selectedAlbumWithCount },
            modifier = modifier,
        )
    } else {
        CollectionsHomeView(
            albums = albums,
            totalMediaCount = totalMediaCount,
            cloudMediaCount = cloudMediaCount,
            deviceMediaCount = deviceMediaCount,
            binnedCount = binnedCount,
            galleryItems = galleryItems,
            vm = vm,
            onSelectCategory = onSelectCategory,
            onOpenBin = { showBin = true },
            onOpenAlbum = { selectedAlbumId = it },
            onCreateAlbum = { showCreateDialog = true },
            onRenameAlbum = { albumToRename = it.album },
            onDeleteAlbum = { albumToDelete = it },
            onBackToPhotos = onBackToPhotos,
            modifier = modifier,
        )
    }

    if (showCreateDialog) {
        CreateOrRenameAlbumDialog(
            initialName = "",
            isRename = false,
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                showCreateDialog = false
                vm.createAlbum(name)
            }
        )
    }

    albumToRename?.let { album ->
        CreateOrRenameAlbumDialog(
            initialName = album.name,
            isRename = true,
            onDismiss = { albumToRename = null },
            onConfirm = { newName ->
                albumToRename = null
                vm.renameAlbum(album.id, newName)
            }
        )
    }

    albumToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { albumToDelete = null },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Delete album \"${target.album.name}\"?") },
            text = {
                Text("This album will be removed. Photos and videos in this album will NOT be deleted from your device or cloud storage.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.album.id
                        albumToDelete = null
                        if (selectedAlbumId == id) selectedAlbumId = null
                        vm.deleteAlbum(id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete album")
                }
            },
            dismissButton = {
                TextButton(onClick = { albumToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    showAddPhotosForAlbum?.let { albumId ->
        val albumItemsFlow = remember(albumId) { vm.albumItems(albumId) }
        val albumItems by albumItemsFlow.collectAsStateWithLifecycle(emptyList())
        val existingKeys = remember(albumItems) { albumItems.map { it.mediaKey }.toSet() }

        AddPhotosToAlbumDialog(
            availableItems = galleryItems.filter { it.key !in existingKeys },
            vm = vm,
            onDismiss = { showAddPhotosForAlbum = null },
            onAdd = { selected ->
                showAddPhotosForAlbum = null
                val entities = selected.map { item ->
                    AlbumItemEntity(
                        id = java.util.UUID.randomUUID().toString(),
                        albumId = albumId,
                        mediaKey = item.key,
                        deviceUri = item.deviceUri,
                        cloudKey = item.cloud?.key,
                    )
                }
                vm.addItemsToAlbum(albumId, entities)
            }
        )
    }
}

