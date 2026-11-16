package com.allen.televault.feature.photos

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.allen.televault.core.common.TrackScrolling
import com.allen.televault.feature.home.VaultViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

@Composable
internal fun rememberPeoplePresentation(vm: VaultViewModel, library: List<GalleryItem>): PeoplePresentation {
    val snapshot by vm.people.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val presentation by produceState(PeoplePresentation(), snapshot, library, auth.accountId, destination?.id) {
        value = if (snapshot.account == auth.accountId && snapshot.chat == destination?.id)
            withContext(Dispatchers.Default) { PeoplePresentation.build(snapshot, library) } else PeoplePresentation()
    }
    return presentation.takeIf { it.account == auth.accountId && it.chat == destination?.id } ?: PeoplePresentation()
}

@Composable
internal fun PeoplePreviewRow(vm: VaultViewModel, library: List<GalleryItem>, onPerson: (String) -> Unit,
    onAll: () -> Unit, showMore: Boolean = true) {
    val data = rememberPeoplePresentation(vm, library)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = ((maxWidth.value - if (showMore) 48 else 0) / 76).toInt().coerceIn(1, if (showMore) 5 else 12)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (data.groups.isEmpty()) TextButton(onClick = onAll, modifier = Modifier.weight(1f)) { Text("Open People") }
            data.groups.take(count).forEach { person ->
                Column(Modifier.width(68.dp).clickable { onPerson(person.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    val face = data.covers[person.id]
                    PeopleImage(vm, face?.let { data.byKey[it.mediaKey] }, face, Modifier.size(60.dp).clip(CircleShape))
                    Text(person.name.ifBlank { "Unnamed" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                }
            }
            if (showMore) {
                Spacer(Modifier.weight(1f))
                FilledTonalIconButton(onClick = onAll) { Icon(Icons.Default.MoreHoriz, "View all people") }
            }
        }
    }
}

@Composable
internal fun GalleryPreview(item: GalleryItem, vm: VaultViewModel, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val flow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
    val thumbnail = flow?.collectAsStateWithLifecycle()?.value
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image, null)
        AsyncImage(item.deviceUri ?: thumbnail?.path ?: item.uri, item.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (item.isVideo) Icon(Icons.Default.PlayArrow, "Video", Modifier.align(Alignment.BottomStart).padding(4.dp), tint = androidx.compose.ui.graphics.Color.White)
    }
}

@Composable
internal fun MediaBrowseGrid(title: String, items: List<GalleryItem>, vm: VaultViewModel, onBack: () -> Unit,
    onPhoto: (GalleryItem) -> Unit, showHeader: Boolean = true, modifier: Modifier = Modifier, header: @Composable () -> Unit = {}) {
    BackHandler(onBack = onBack)
    val state = rememberLazyGridState()
    TrackScrolling(state)
    LaunchedEffect(items, state) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet() }
            .distinctUntilChanged().collect { keys ->
                val files = items.filter { it.key in keys && it.deviceUri == null }.mapNotNull { it.cloud }
                vm.thumbnailWindow("browse-grid", files, keys)
            }
    }
    DisposableEffect(Unit) { onDispose { vm.thumbnailWindow("browse-grid", emptyList()) } }
    Column(modifier.fillMaxSize()) {
        if (showHeader) Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(title, style = MaterialTheme.typography.titleLarge)
        }
        header()
        if (items.isEmpty()) Text("No media here yet", Modifier.padding(24.dp))
        LazyVerticalGrid(GridCells.Fixed(3), state = state, contentPadding = PaddingValues(bottom = 100.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(items, key = { it.key }) { item -> GalleryPreview(item, vm, Modifier.aspectRatio(1f)) { onPhoto(item) } }
        }
    }
}

@Composable
internal fun PhotoSearchScreen(vm: VaultViewModel, library: List<GalleryItem>, category: String,
    onBack: () -> Unit, onPeople: (String?) -> Unit, onPhoto: (GalleryItem) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable(category) { mutableStateOf(category) }
    val starred by vm.starredFiles.collectAsStateWithLifecycle()
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    val albums = remember(device) { device.associate { it.uri to it.album } }
    val people = rememberPeoplePresentation(vm, library)
    val matches by produceState(emptyList<GalleryItem>(), library, query, filter, starred, albums, people) {
        value = withContext(Dispatchers.Default) {
            val namedKeys = if (query.isBlank()) emptySet() else people.groups.filter { it.name.isNotBlank() && it.name.contains(query.trim(), true) }
                .flatMap { people.photos[it.id].orEmpty() }.mapTo(hashSetOf()) { it.mediaKey }
            library.filter { item ->
                val categoryMatches = when (filter) {
                    "Videos" -> item.isVideo
                    "Screenshots" -> PhotoBrowsePolicy.screenshot(item.name, albums[item.deviceUri].orEmpty())
                    "Favourites" -> item.cloud?.key in starred
                    else -> true
                }
                categoryMatches && (PhotoDiscovery.matches(item.name, item.createdAt, item.isVideo, query) ||
                    item.key in namedKeys || item.deviceUri in namedKeys || item.cloud?.key in namedKeys)
            }
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close photo search") }
            OutlinedTextField(query, { query = it }, placeholder = { Text("Search names, dates or years") }, singleLine = true,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(28.dp),
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") } })
        }
        if (query.isBlank() && filter == "All") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PeoplePreviewRow(vm, library, { onPeople(it) }, { onPeople(null) })
                listOf("Videos" to Icons.Default.Videocam, "Screenshots" to Icons.Default.Screenshot, "Favourites" to Icons.Default.Favorite).forEach { (label, icon) ->
                    FilledTonalButton(onClick = { filter = label }, modifier = Modifier.fillMaxWidth()) {
                        Icon(icon, null); Spacer(Modifier.width(12.dp)); Text(label, Modifier.weight(1f))
                    }
                }
            }
        } else {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${matches.size} results", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (filter != "All") InputChip(true, { filter = "All" }, label = { Text(filter) }, trailingIcon = { Icon(Icons.Default.Close, "Clear category", Modifier.size(16.dp)) })
            }
            // The nested browser owns only the results grid; its back action keeps this search page.
            MediaBrowseGrid("", matches, vm, onBack, onPhoto, showHeader = false, modifier = Modifier.weight(1f))
        }
    }
    BackHandler { if (query.isNotEmpty() || filter != "All") { query = ""; filter = "All" } else onBack() }
}
