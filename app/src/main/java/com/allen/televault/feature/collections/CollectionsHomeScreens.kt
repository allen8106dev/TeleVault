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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.rememberAsyncImagePainter
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.data.local.AlbumWithCount
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.photos.PhotosThumbnailState
import kotlinx.coroutines.flow.filter

@Composable
internal fun CollectionsHomeView(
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
    com.allen.televault.core.common.TrackScrolling(gridState)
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
                    ?: remember { mutableStateOf(PhotosThumbnailState.UiState()) })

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
