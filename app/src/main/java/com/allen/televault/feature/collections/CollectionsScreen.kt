package com.allen.televault.feature.collections

import com.allen.televault.core.common.pageEntrance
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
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
    onOpenViewer: (GalleryItem) -> Unit,
    onOpenPeople: (String?) -> Unit,
    onBackToPhotos: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    var showBin by rememberSaveable { mutableStateOf(false) }
    var showAllAlbums by rememberSaveable { mutableStateOf(false) }
    var showAllDevice by rememberSaveable { mutableStateOf(false) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var deviceAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    val deviceFolders = rememberDeviceAlbums(vm, galleryItems)
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var albumToRename by remember { mutableStateOf<AlbumEntity?>(null) }
    var albumToDelete by remember { mutableStateOf<AlbumWithCount?>(null) }
    var showAddPhotosForAlbum by remember { mutableStateOf<String?>(null) }
    val binnedMedia by vm.binnedMedia.collectAsStateWithLifecycle()

    val selectedAlbumWithCount = remember(albums, selectedAlbumId) {
        albums.firstOrNull { it.album.id == selectedAlbumId }
    }

    // System Back closes an open album or Bin detail view, returning to the collections list.
    androidx.activity.compose.BackHandler {
        when {
            selectedCategory != null -> selectedCategory = null
            showBin -> showBin = false
            selectedAlbumWithCount != null -> selectedAlbumId = null
            deviceAlbum != null -> deviceAlbum = null
            showAllDevice -> showAllDevice = false
            showAllAlbums -> showAllAlbums = false
            else -> onBackToPhotos()
        }
    }
    val pageModifier = modifier.pageEntrance(listOf(selectedCategory, showBin, selectedAlbumId, deviceAlbum, showAllDevice, showAllAlbums))
    if (selectedCategory != null) {
        val starred by vm.starredFiles.collectAsStateWithLifecycle()
        val photos by vm.devicePhotos.collectAsStateWithLifecycle()
        val matches by produceState(emptyList<GalleryItem>(), selectedCategory, galleryItems, starred, photos) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val folders = photos.associate { it.uri to it.album }
                galleryItems.filter { item ->
                    if (selectedCategory == "Favourites") item.cloud?.key in starred
                    else com.allen.televault.feature.photos.PhotoBrowsePolicy.screenshot(item.name, folders[item.deviceUri].orEmpty())
                }
            }
        }
        com.allen.televault.feature.photos.MediaBrowseGrid(selectedCategory.orEmpty(), matches, vm,
            onBack = { selectedCategory = null }, onPhoto = onOpenViewer, modifier = pageModifier)
    } else if (showBin) {
        BinDetailView(
            items = binnedMedia,
            vm = vm,
            onBack = { showBin = false },
            modifier = pageModifier,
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
            modifier = pageModifier,
        )
    } else if (deviceAlbum != null) {
        val folder = deviceFolders.firstOrNull { it.name == deviceAlbum }
        com.allen.televault.feature.photos.MediaBrowseGrid(deviceAlbum.orEmpty(), folder?.items.orEmpty(), vm,
            onBack = { deviceAlbum = null }, onPhoto = onOpenViewer, modifier = pageModifier) {
            val prefs by vm.backupPrefs.collectAsStateWithLifecycle()
            val auth by vm.auth.collectAsStateWithLifecycle()
            val destination by vm.destination.collectAsStateWithLifecycle()
            val busy by vm.busy.collectAsStateWithLifecycle()
            val enabled = prefs.enabled && prefs.account == auth.accountId && prefs.chat == destination?.id &&
                (prefs.albums.isEmpty() || deviceAlbum in prefs.albums)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Back up this folder", Modifier.weight(1f))
                Switch(enabled, onCheckedChange = { deviceAlbum?.let { name -> vm.setDeviceAlbumBackup(name, it) } }, enabled = !busy)
            }
            Text(if (prefs.videos) "Includes videos. Global pause, Wi-Fi and charging settings still apply."
                else "Photos only. Enable videos in Backup to include them.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        }
    } else if (showAllDevice) {
        AllDeviceAlbumsView(deviceFolders, vm, onOpen = { deviceAlbum = it }, onBack = { showAllDevice = false }, pageModifier)
    } else if (showAllAlbums) {
        AllAlbumsView(albums, galleryItems, vm, onBack = { showAllAlbums = false }, onCreate = { showCreateDialog = true },
            onOpen = { selectedAlbumId = it }, onRename = { albumToRename = it.album }, onDelete = { albumToDelete = it }, modifier = pageModifier)
    } else {
        CollectionsHomeView(
            albums = albums,
            folders = deviceFolders,
            binnedCount = binnedCount,
            galleryItems = galleryItems,
            vm = vm,
            onSelectCategory = { selectedCategory = it },
            onOpenBin = { showBin = true },
            onOpenAlbum = { selectedAlbumId = it },
            onCreateAlbum = { showCreateDialog = true },
            onRenameAlbum = { albumToRename = it.album },
            onDeleteAlbum = { albumToDelete = it },
            onBackToPhotos = onBackToPhotos,
            onOpenDeviceAlbum = { deviceAlbum = it },
            onAllDeviceAlbums = { showAllDevice = true },
            onAllAlbums = { showAllAlbums = true },
            onOpenPeople = onOpenPeople,
            modifier = pageModifier,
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

