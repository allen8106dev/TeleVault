package com.allen.televault.feature.collections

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.allen.televault.feature.photos.galleryThumbnailModel
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.data.local.AlbumItemEntity
import com.allen.televault.data.local.AlbumWithCount
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.photos.PhotosThumbnailState
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Preserve the original key priority while preparing a large album away from composition. */
internal fun resolveAlbumMedia(albumId: String, albumItems: List<AlbumItemEntity>, library: List<GalleryItem>): List<GalleryItem> {
    val byKey = library.associateBy { it.key }
    val byCloud = library.mapNotNull { item -> item.cloud?.key?.let { it to item } }.toMap()
    val byDevice = library.mapNotNull { item -> item.deviceUri?.let { it to item } }.toMap()
    return albumItems.asSequence().filter { it.albumId == albumId }.mapNotNull { entity ->
        byKey[entity.mediaKey] ?: entity.cloudKey?.let(byCloud::get) ?: entity.deviceUri?.let(byDevice::get)
    }.toList()
}

private class AlbumResolutionScope(
    val account: Long,
    val destination: Long?,
    val albumId: String,
    val items: List<AlbumItemEntity>,
    val library: List<GalleryItem>,
) {
    override fun equals(other: Any?): Boolean = other is AlbumResolutionScope && account == other.account &&
        destination == other.destination && albumId == other.albumId && items === other.items && library === other.library
    override fun hashCode(): Int = 31 * (31 * (31 * (31 * account.hashCode() + destination.hashCode()) + albumId.hashCode()) +
        System.identityHashCode(items)) + System.identityHashCode(library)
}

private data class AlbumResolution(val scope: AlbumResolutionScope, val items: List<GalleryItem>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumDetailView(
    albumWithCount: AlbumWithCount,
    albumItems: List<AlbumItemEntity>,
    galleryItems: List<GalleryItem>,
    vm: VaultViewModel,
    onBack: () -> Unit,
    onOpenViewer: (GalleryItem) -> Unit,
    onAddPhotos: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val resolutionScope = AlbumResolutionScope(auth.accountId, destination?.id, albumWithCount.album.id, albumItems, galleryItems)
    val resolution by produceState<AlbumResolution?>(null, resolutionScope) {
        if (albumWithCount.album.accountId == auth.accountId) {
            val items = withContext(Dispatchers.Default) {
                val scopedLibrary = galleryItems.filter { item -> item.cloud?.let {
                    it.accountId == resolutionScope.account && it.chatId == resolutionScope.destination
                } ?: true }
                resolveAlbumMedia(resolutionScope.albumId, albumItems, scopedLibrary)
            }
            value = AlbumResolution(resolutionScope, items)
        }
    }
    val resolvedItems = resolution?.takeIf { it.scope == resolutionScope }?.items

    var selectionMode by rememberSaveable(albumWithCount.album.id) { mutableStateOf(false) }
    val selectedKeys = remember(albumWithCount.album.id) { mutableStateListOf<String>() }
    var showMenu by remember { mutableStateOf(false) }
    // Keep the scroll position while a refreshed index is prepared in the background.
    val gridState = rememberLazyGridState()

    Column(modifier = modifier.fillMaxSize()) {
        // App bar for album
        TopAppBar(
            title = {
                Column {
                    Text(
                        albumWithCount.album.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${albumWithCount.itemCount} items",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to collections")
                }
            },
            actions = {
                if (selectionMode) {
                    IconButton(onClick = {
                        if (selectedKeys.isNotEmpty()) {
                            vm.removeItemsFromAlbum(albumWithCount.album.id, selectedKeys.toList())
                            selectedKeys.clear()
                            selectionMode = false
                        }
                    }) {
                        Icon(Icons.Default.RemoveCircleOutline, contentDescription = "Remove from album")
                    }
                    TextButton(onClick = { selectionMode = false; selectedKeys.clear() }) {
                        Text("Done")
                    }
                } else {
                    IconButton(onClick = onAddPhotos) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Add photos")
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Options")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Add photos") },
                                leadingIcon = { Icon(Icons.Default.AddPhotoAlternate, null) },
                                onClick = { showMenu = false; onAddPhotos() }
                            )
                            DropdownMenuItem(
                                text = { Text("Select items") },
                                leadingIcon = { Icon(Icons.Default.Checklist, null) },
                                onClick = { showMenu = false; selectionMode = true }
                            )
                            DropdownMenuItem(
                                text = { Text("Rename album") },
                                leadingIcon = { Icon(Icons.Default.Edit, null) },
                                onClick = { showMenu = false; onRename() }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Delete album", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                onClick = { showMenu = false; onDelete() }
                            )
                        }
                    }
                }
            }
        )

        if (selectionMode) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${selectedKeys.size} selected",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Removing from album keeps the original files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (resolvedItems == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (resolvedItems.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(32.dp)
                ) {
                    Icon(
                        Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "This album is empty",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Add photos and videos to this album from your library.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onAddPhotos) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add photos")
                    }
                }
            }
        } else {
            com.allen.televault.core.common.TrackScrolling(gridState)
            ThumbnailWindowEffect("album:${albumWithCount.album.id}", resolvedItems, gridState, vm)
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(110.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                items(resolvedItems, key = { it.key }) { item ->
                    val isSelected = item.key in selectedKeys
                    val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                    val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle()
                        ?: remember { mutableStateOf(PhotosThumbnailState.UiState()) })

                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .combinedClickable(
                                onClick = {
                                    if (selectionMode) {
                                        if (isSelected) selectedKeys.remove(item.key)
                                        else selectedKeys.add(item.key)
                                    } else {
                                        onOpenViewer(item)
                                    }
                                },
                                onLongClick = {
                                    selectionMode = true
                                    if (isSelected) selectedKeys.remove(item.key)
                                    else selectedKeys.add(item.key)
                                }
                            )
                    ) {
                        val image = item.deviceUri ?: thumbnail.path
                        if (image != null) {
                            AsyncImage(
                                model = galleryThumbnailModel(item, image),
                                contentDescription = item.name,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Icon(
                                if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image,
                                contentDescription = null,
                                modifier = Modifier.align(Alignment.Center).size(32.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Badges
                        val storageIndicator = com.allen.televault.data.local.MediaStatusPolicy.storageIndicator(
                            hasLocal = item.deviceUri != null,
                            hasVerifiedCloud = item.cloud != null
                        )
                        if (storageIndicator == com.allen.televault.data.local.MediaStorageIndicator.CLOUD || item.isVideo) {
                            Surface(
                                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (storageIndicator == com.allen.televault.data.local.MediaStorageIndicator.CLOUD) {
                                        Icon(Icons.Default.CloudDone, "In cloud", Modifier.size(14.dp))
                                    }
                                    if (item.isVideo) Icon(Icons.Default.PlayArrow, "Video", Modifier.size(14.dp))
                                }
                            }
                        }

                        if (isSelected) {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)))
                            Surface(
                                modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primary
                            ) {
                                Icon(Icons.Default.Check, "Selected", Modifier.padding(4.dp).size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CreateOrRenameAlbumDialog(
    initialName: String,
    isRename: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isRename) "Rename album" else "New album") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Album name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(if (isRename) "Rename" else "Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
internal fun AddPhotosToAlbumDialog(
    availableItems: List<GalleryItem>,
    vm: VaultViewModel,
    onDismiss: () -> Unit,
    onAdd: (List<GalleryItem>) -> Unit,
) {
    val selected = remember { mutableStateListOf<String>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add photos to album") },
        text = {
            if (availableItems.isEmpty()) {
                Text("All available library items are already in this album.")
            } else {
                Box(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    val pickerGrid = rememberLazyGridState()
                    com.allen.televault.core.common.TrackScrolling(pickerGrid)
                    LazyVerticalGrid(
                        state = pickerGrid,
                        columns = GridCells.Adaptive(80.dp),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(availableItems, key = { it.key }) { item ->
                            val isSelected = item.key in selected
                            val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                            val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle()
                                ?: remember { mutableStateOf(PhotosThumbnailState.UiState()) })
                            val image = item.deviceUri ?: thumbnail.path

                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .clickable {
                                        if (isSelected) selected.remove(item.key) else selected.add(item.key)
                                    }
                            ) {
                                if (image != null) {
                                    AsyncImage(galleryThumbnailModel(item, image), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                } else {
                                    Icon(
                                        if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image,
                                        null,
                                        Modifier.align(Alignment.Center).size(24.dp)
                                    )
                                }
                                if (isSelected) {
                                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)))
                                    Surface(
                                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.primary
                                    ) {
                                        Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chosen = availableItems.filter { it.key in selected }
                    onAdd(chosen)
                },
                enabled = selected.isNotEmpty()
            ) {
                Text("Add (${selected.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun AddToAlbumSelectionDialog(
    albums: List<AlbumWithCount>,
    onDismiss: () -> Unit,
    onSelectAlbum: (albumId: String) -> Unit,
    onCreateNewAlbum: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to album") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCreateNewAlbum,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Create new album")
                }

                if (albums.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Existing albums", style = MaterialTheme.typography.labelMedium)
                    albums.forEach { albumWithCount ->
                        ListItem(
                            headlineContent = { Text(albumWithCount.album.name) },
                            supportingContent = { Text("${albumWithCount.itemCount} items") },
                            leadingContent = { Icon(Icons.Default.FolderSpecial, null) },
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectAlbum(albumWithCount.album.id) }
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
