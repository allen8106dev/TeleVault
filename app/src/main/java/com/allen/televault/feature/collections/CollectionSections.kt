package com.allen.televault.feature.collections

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.data.local.AlbumWithCount
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.photos.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.allen.televault.core.common.viewport

internal data class DeviceAlbum(val name: String, val items: List<GalleryItem>)

private class LibraryIndexScope(val account: Long, val destination: Long?, val library: List<GalleryItem>) {
    override fun equals(other: Any?): Boolean = other is LibraryIndexScope && account == other.account &&
        destination == other.destination && library === other.library
    override fun hashCode(): Int = 31 * (31 * account.hashCode() + destination.hashCode()) + System.identityHashCode(library)
}

private data class LibraryIndex(val scope: LibraryIndexScope, val items: Map<String, GalleryItem>)

@Composable
private fun rememberLibraryIndex(vm: VaultViewModel, library: List<GalleryItem>): Map<String, GalleryItem> {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val scope = LibraryIndexScope(auth.accountId, destination?.id, library)
    val index by produceState<LibraryIndex?>(null, scope) {
        val items = withContext(Dispatchers.Default) {
            library.asSequence().filter { item -> item.cloud?.let {
                it.accountId == scope.account && it.chatId == scope.destination
            } ?: true }.associateBy { it.key }
        }
        value = LibraryIndex(scope, items)
    }
    return index?.takeIf { it.scope == scope }?.items.orEmpty()
}

@Composable
internal fun rememberDeviceAlbums(vm: VaultViewModel, library: List<GalleryItem>): List<DeviceAlbum> {
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    val folders by produceState(emptyList<DeviceAlbum>(), device, library) {
        value = withContext(Dispatchers.Default) {
            val byUri = library.mapNotNull { item -> item.deviceUri?.let { it to item } }.toMap()
            device.groupBy { it.album.ifBlank { "Other" } }.mapNotNull { (name, photos) ->
                photos.mapNotNull { byUri[it.uri] }.distinctBy { it.key }.takeIf { it.isNotEmpty() }?.let { DeviceAlbum(name, it) }
            }.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
        }
    }
    return folders
}

@Composable
internal fun DeviceAlbumCard(album: DeviceAlbum, vm: VaultViewModel, onOpen: () -> Unit) {
    val prefs by vm.backupPrefs.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val enabled = prefs.enabled && prefs.account == auth.accountId && prefs.chat == destination?.id &&
        (prefs.albums.isEmpty() || album.name in prefs.albums)
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            album.items.firstOrNull()?.let { cover -> GalleryPreview(cover, vm, Modifier.fillMaxWidth().aspectRatio(1.25f), onOpen) }
            Text(album.name, Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 10.dp, end = 10.dp, top = 8.dp), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text("${album.items.size} items", Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Backup", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                Switch(enabled, onCheckedChange = { vm.setDeviceAlbumBackup(album.name, it) }, enabled = !busy)
            }
        }
    }
}

@Composable
private fun <T> PreviewSection(title: String, values: List<T>, onViewAll: () -> Unit,
    onCreate: (() -> Unit)? = null, content: @Composable (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (onCreate != null) IconButton(onClick = onCreate) { Icon(Icons.Default.Add, "Create album") }
            TextButton(onClick = onViewAll) { Text("View all") }
        }
        if (values.isEmpty()) Text("Nothing here yet", style = MaterialTheme.typography.bodySmall)
        else BoxWithConstraints(Modifier.fillMaxWidth()) {
            val slots = ((maxWidth.value + 12) / 142).toInt().coerceIn(1, 8)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                values.take(slots).forEach { value -> Box(Modifier.weight(1f)) { content(value) } }
                repeat((slots - values.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun CollectionsHomeView(albums: List<AlbumWithCount>, binnedCount: Int, galleryItems: List<GalleryItem>, vm: VaultViewModel,
    folders: List<DeviceAlbum>,
    onSelectCategory: (String) -> Unit, onOpenBin: () -> Unit, onOpenAlbum: (String) -> Unit,
    onCreateAlbum: () -> Unit, onRenameAlbum: (AlbumWithCount) -> Unit, onDeleteAlbum: (AlbumWithCount) -> Unit,
    onBackToPhotos: () -> Unit, onOpenDeviceAlbum: (String) -> Unit, onAllDeviceAlbums: () -> Unit,
    onAllAlbums: () -> Unit, onOpenPeople: (String?) -> Unit, modifier: Modifier = Modifier) {
    val byKey = rememberLibraryIndex(vm, galleryItems)
    val covers = remember(albums, byKey, folders) {
        (albums.mapNotNull { it.album.coverMediaKey?.let(byKey::get) } + folders.mapNotNull { it.items.firstOrNull() })
            .mapNotNull { it.cloud }.distinctBy { it.key }.take(20)
    }
    DisposableEffect(covers) {
        vm.thumbnailWindow("collection-previews", covers, covers.mapTo(hashSetOf()) { it.key })
        onDispose { vm.thumbnailWindow("collection-previews", emptyList()) }
    }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(scroll)
    LazyColumn(state = scroll, modifier = modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBackToPhotos) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Photos") }
            Text("Collections", style = MaterialTheme.typography.titleLarge)
        } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Favourites" to Icons.Default.Favorite, "Screenshots" to Icons.Default.Screenshot, "Bin" to Icons.Default.Delete).forEach { (label, icon) ->
                Surface(onClick = { if (label == "Bin") onOpenBin() else onSelectCategory(label) }, modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(icon, null); Text(if (label == "Bin") "Bin ($binnedCount)" else label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        } }
        item { Column {
            PreviewSection("On this device", folders, onAllDeviceAlbums) { folder -> DeviceAlbumCard(folder, vm) { onOpenDeviceAlbum(folder.name) } }
            Text("Video, Wi-Fi, charging and pause settings follow Backup. Only accessible media is shown.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
        } }
        item { PreviewSection("Albums", albums, onAllAlbums, onCreateAlbum) { album ->
            AlbumCard(album, album.album.coverMediaKey?.let(byKey::get), vm,
                onClick = { onOpenAlbum(album.album.id) }, onRename = { onRenameAlbum(album) }, onDelete = { onDeleteAlbum(album) })
        } }
        item { Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("People", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { onOpenPeople(null) }) { Text("View all") }
            }
            PeoplePreviewRow(vm, galleryItems, { onOpenPeople(it) }, { onOpenPeople(null) }, showMore = false)
        } }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
internal fun AllDeviceAlbumsView(folders: List<DeviceAlbum>, vm: VaultViewModel, onOpen: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Collections") }
            Text("On this device", style = MaterialTheme.typography.titleLarge)
        }
        val state = rememberLazyGridState()
        com.allen.televault.core.common.TrackScrolling(state)
        LaunchedEffect(folders, state) {
            snapshotFlow { state.viewport() }.collect {
                val visible = state.layoutInfo.visibleItemsInfo
                val shown = if (visible.isEmpty()) folders.take(12) else visible.take(12).mapNotNull { info ->
                    folders.getOrNull(info.index)?.takeIf { it.name == info.key }
                }
                val covers = shown.mapNotNull { it.items.firstOrNull()?.takeIf { it.deviceUri == null }?.cloud }
                vm.thumbnailWindow("device-album-covers", covers, covers.mapTo(hashSetOf()) { it.key })
            }
        }
        DisposableEffect(Unit) {
            onDispose { vm.thumbnailWindow("device-album-covers", emptyList()) }
        }
        LazyVerticalGrid(GridCells.Adaptive(142.dp), state = state, contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(folders, key = { it.name }) { folder -> DeviceAlbumCard(folder, vm) { onOpen(folder.name) } }
        }
    }
}

@Composable
internal fun AllAlbumsView(albums: List<AlbumWithCount>, library: List<GalleryItem>, vm: VaultViewModel, onBack: () -> Unit,
    onCreate: () -> Unit, onOpen: (String) -> Unit, onRename: (AlbumWithCount) -> Unit, onDelete: (AlbumWithCount) -> Unit,
    modifier: Modifier = Modifier) {
    val state = rememberLazyGridState()
    com.allen.televault.core.common.TrackScrolling(state)
    val byKey = rememberLibraryIndex(vm, library)
    LaunchedEffect(albums, byKey, state) {
        snapshotFlow { state.viewport() }.collect {
            val visible = state.layoutInfo.visibleItemsInfo
            val shown = if (visible.isEmpty()) albums.take(12) else visible.take(12).mapNotNull { info ->
                albums.getOrNull(info.index)?.takeIf { it.album.id == info.key }
            }
            val covers = shown.mapNotNull { it.album.coverMediaKey?.let(byKey::get)?.takeIf { it.deviceUri == null }?.cloud }
            vm.thumbnailWindow("all-album-covers", covers, covers.mapTo(hashSetOf()) { it.key })
        }
    }
    DisposableEffect(Unit) {
        onDispose { vm.thumbnailWindow("all-album-covers", emptyList()) }
    }
    Column(modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Collections") }
            Text("Albums", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onCreate) { Text("New album") }
        }
        if (albums.isEmpty()) Text("Create an album to organise your photos and videos.", Modifier.padding(16.dp))
        LazyVerticalGrid(GridCells.Adaptive(142.dp), state = state, contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(albums, key = { it.album.id }) { album ->
                AlbumCard(album, album.album.coverMediaKey?.let(byKey::get), vm,
                    { onOpen(album.album.id) }, { onRename(album) }, { onDelete(album) })
            }
        }
    }
}
