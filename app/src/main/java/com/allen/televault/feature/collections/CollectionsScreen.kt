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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.rememberAsyncImagePainter
import com.allen.televault.core.navigation.GalleryItem
import com.allen.televault.core.navigation.createMediaDeleteRequest
import com.allen.televault.data.local.AlbumEntity
import com.allen.televault.data.local.AlbumItemEntity
import com.allen.televault.data.local.AlbumWithCount
import com.allen.televault.data.local.BinnedMediaEntity
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.PermanentDeleteResult
import com.allen.televault.domain.model.humanSize
import com.allen.televault.feature.home.VaultViewModel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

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

@Composable
private fun CollectionsHomeView(
    albums: List<AlbumWithCount>,
    totalMediaCount: Int,
    cloudMediaCount: Int,
    deviceMediaCount: Int,
    binnedCount: Int,
    galleryItems: List<GalleryItem>,
    vm: VaultViewModel,
    onSelectCategory: (source: String) -> Unit,
    onOpenBin: () -> Unit,
    onOpenAlbum: (albumId: String) -> Unit,
    onCreateAlbum: () -> Unit,
    onRenameAlbum: (AlbumWithCount) -> Unit,
    onDeleteAlbum: (AlbumWithCount) -> Unit,
    onBackToPhotos: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val itemsByKey = remember(galleryItems) { galleryItems.associateBy { it.key } }
    val gridState = rememberLazyGridState()
    // Eagerly seed all album cover thumbnails so they are visible even before the lazy
    // grid measures its first frame. Without this, snapshotFlow emits an empty
    // visible-items list on first composition, which would remove the window and cancel
    // any in-flight thumbnail jobs inherited from the Photos screen.
    val allCoverFiles = remember(albums, itemsByKey) {
        albums.mapNotNull { it.album.coverMediaKey?.let(itemsByKey::get)?.cloud }.distinctBy { it.key }
    }
    LaunchedEffect(allCoverFiles) {
        if (allCoverFiles.isNotEmpty()) {
            // Seed thumbnail loads, while only visible album cards can request a full-image fallback.
            vm.thumbnailWindow("album-covers", allCoverFiles, emptySet())
        }
    }
    LaunchedEffect(albums, itemsByKey, gridState) {
        snapshotFlow {
            val visibleIds = gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet()
            // Fall back to all covers when the grid has not yet measured (empty visibleIds).
            val candidates = if (visibleIds.isEmpty()) albums
            else albums.filter { it.album.id in visibleIds }
            candidates.mapNotNull { album ->
                album.album.coverMediaKey?.let(itemsByKey::get)?.cloud
            }.distinctBy { it.key }
        }.filter { it.isNotEmpty() }.collect { files -> vm.thumbnailWindow("album-covers", files, files.map { it.key }.toSet()) }
    }
    DisposableEffect(Unit) { onDispose { vm.thumbnailWindow("album-covers", emptyList()) } }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(150.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: Collections title with back button
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBackToPhotos) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to Photos"
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    "Collections",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Section: Media categories
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "Media Categories",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
        }

        item {
            CategoryCard(
                title = "All media",
                count = totalMediaCount,
                icon = Icons.Default.PhotoLibrary,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onSelectCategory("All") }
            )
        }

        item {
            CategoryCard(
                title = "Cloud media",
                count = cloudMediaCount,
                icon = Icons.Default.CloudDone,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = { onSelectCategory("Cloud") }
            )
        }

        item {
            CategoryCard(
                title = "Device media",
                count = deviceMediaCount,
                icon = Icons.Default.PhoneAndroid,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                onClick = { onSelectCategory("Device") }
            )
        }

        item {
            CategoryCard(
                title = "Bin",
                count = binnedCount,
                icon = Icons.Default.Delete,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                onClick = onOpenBin
            )
        }

        // Section: Albums
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Albums",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onCreateAlbum) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New album")
                }
            }
        }

        if (albums.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Default.FolderSpecial,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            "No albums yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Create albums to organize your favorite photos and videos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onCreateAlbum) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Create album")
                        }
                    }
                }
            }
        } else {
            items(albums, key = { it.album.id }) { albumWithCount ->
                AlbumCard(
                    albumWithCount = albumWithCount,
                    coverItem = albumWithCount.album.coverMediaKey?.let { itemsByKey[it] },
                    vm = vm,
                    onClick = { onOpenAlbum(albumWithCount.album.id) },
                    onRename = { onRenameAlbum(albumWithCount) },
                    onDelete = { onDeleteAlbum(albumWithCount) },
                )
            }
        }
    }
}

@Composable
private fun CategoryCard(
    title: String,
    count: Int,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .fillMaxWidth()
            .height(110.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Column {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "$count ${if (count == 1) "item" else "items"}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun AlbumCard(
    albumWithCount: AlbumWithCount,
    coverItem: GalleryItem?,
    vm: VaultViewModel,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showMenu by remember { mutableStateOf(false) }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center
            ) {
                val thumbnailFlow = remember(coverItem?.cloud?.key) {
                    coverItem?.cloud?.let { vm.thumbnailState(it.key) }
                }
                val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle()
                    ?: remember { mutableStateOf(VaultViewModel.ThumbnailUiState()) })

                val image = coverItem?.deviceUri ?: thumbnail.path
                if (image != null) {
                    val painter = rememberAsyncImagePainter(image)
                    Image(
                        painter = painter,
                        contentDescription = albumWithCount.album.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        Icons.Default.FolderSpecial,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }

                Box(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Album options",
                                modifier = Modifier.padding(6.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                            onClick = { showMenu = false; onRename() }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete album", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { showMenu = false; onDelete() }
                        )
                    }
                }
            }

            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    albumWithCount.album.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${albumWithCount.itemCount} ${if (albumWithCount.itemCount == 1) "item" else "items"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumDetailView(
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
    val itemsByKey = remember(galleryItems) { galleryItems.associateBy { it.key } }
    val itemsByCloudKey = remember(galleryItems) { galleryItems.filter { it.cloud != null }.associateBy { it.cloud!!.key } }
    val itemsByDeviceUri = remember(galleryItems) { galleryItems.filter { it.deviceUri != null }.associateBy { it.deviceUri!! } }

    val resolvedItems = remember(albumItems, itemsByKey, itemsByCloudKey, itemsByDeviceUri) {
        albumItems.mapNotNull { entity ->
            itemsByKey[entity.mediaKey]
                ?: entity.cloudKey?.let { itemsByCloudKey[it] }
                ?: entity.deviceUri?.let { itemsByDeviceUri[it] }
        }
    }

    var selectionMode by rememberSaveable { mutableStateOf(false) }
    val selectedKeys = remember { mutableStateListOf<String>() }
    var showMenu by remember { mutableStateOf(false) }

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

        if (resolvedItems.isEmpty()) {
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
            val gridState = rememberLazyGridState()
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
                        ?: remember { mutableStateOf(VaultViewModel.ThumbnailUiState()) })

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
                            val painter = rememberAsyncImagePainter(image)
                            Image(
                                painter = painter,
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
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(80.dp),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(availableItems, key = { it.key }) { item ->
                            val isSelected = item.key in selected
                            val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                            val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle()
                                ?: remember { mutableStateOf(VaultViewModel.ThumbnailUiState()) })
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
                                    val painter = rememberAsyncImagePainter(image)
                                    Image(painter, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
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
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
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

@Composable
private fun ThumbnailWindowEffect(
    consumer: String,
    items: List<GalleryItem>,
    gridState: LazyGridState,
    vm: VaultViewModel,
) {
    // Seed the window immediately with all cloud files so thumbnails start loading
    // before the lazy grid has measured its first frame. Without this, the first
    // snapshotFlow emission (empty visible-items before layout) would remove the
    // window and cancel any inherited thumbnail jobs.
    LaunchedEffect(consumer, items) {
        val allCloud = items.mapNotNull { it.cloud }.distinctBy { it.key }
        if (allCloud.isNotEmpty()) vm.thumbnailWindow(consumer, allCloud, emptySet())
    }
    LaunchedEffect(consumer, items, gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo.visibleItemsInfo
            val byKey = items.withIndex().associate { it.value.key to it.index }
            val positions = info.mapNotNull { vis -> (vis.key as? String)?.let(byKey::get) }
            if (positions.isEmpty()) null  // not yet measured; keep existing window
            else {
                val first = (positions.min() - 6).coerceAtLeast(0)
                val last = (positions.max() + 6).coerceAtMost(items.lastIndex)
                val window = items.subList(first, last + 1)
                val cloudFiles = window.mapNotNull { it.cloud }.distinctBy { it.key }
                val visible = info.mapNotNull { vis -> items.find { it.key == vis.key }?.cloud?.key }.toSet()
                cloudFiles to visible
            }
        }.filterNotNull().collect { (cloudFiles, visible) -> vm.thumbnailWindow(consumer, cloudFiles, visible) }
    }
    DisposableEffect(consumer) { onDispose { vm.thumbnailWindow(consumer, emptyList()) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BinDetailView(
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
                    val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(VaultViewModel.ThumbnailUiState()) })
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

