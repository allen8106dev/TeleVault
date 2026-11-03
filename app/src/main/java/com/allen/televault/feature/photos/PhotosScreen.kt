package com.allen.televault.feature.photos

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import androidx.navigation.compose.*
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.isVideo
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.collections.CollectionsScreen
import com.allen.televault.feature.collections.AddToAlbumSelectionDialog
import com.allen.televault.feature.collections.CreateOrRenameAlbumDialog
import com.allen.televault.feature.photos.MediaActionDrawer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.allen.televault.core.navigation.EmptyState

internal data class GalleryItem(val key: String, val name: String, val uri: Any?, val createdAt: Long, val isVideo: Boolean, val status: String, val cloud: CloudFileEntity? = null, val deviceUri: String? = null, val size: Long = 0) {
    fun selectable() = GallerySelectable(key, size, createdAt, isVideo, deviceUri, cloud?.key, name, cloud?.mimeType ?: "")
}

private data class GallerySnapshot(
    val scope: GallerySnapshotScope? = null,
    val items: List<GalleryItem> = emptyList(),
    val library: List<GalleryItem> = emptyList(),
    val selectables: List<GallerySelectable> = emptyList(),
    val positions: Map<String, Int> = emptyMap(),
    val sections: List<Pair<String, List<GalleryItem>>> = emptyList(),
    val photosByUri: Map<String, DevicePhoto> = emptyMap(),
)

internal class GallerySnapshotScope(
    private val accountId: Long,
    private val destinationId: Long,
    private val source: String,
    private val device: List<DevicePhoto>,
    private val files: List<CloudFileEntity>,
    private val transfers: List<GalleryTransferRecord>,
) {
    fun canDisplayFor(accountId: Long, destinationId: Long, source: String): Boolean =
        this.accountId == accountId && this.destinationId == destinationId && this.source == source

    // Input lists are immutable snapshots; identity avoids walking a large gallery on every
    // Compose recomposition while still invalidating readiness whenever a source emits a new list.
    override fun equals(other: Any?): Boolean = other is GallerySnapshotScope &&
        accountId == other.accountId && destinationId == other.destinationId && source == other.source &&
        device === other.device && files === other.files && transfers === other.transfers

    override fun hashCode(): Int {
        var result = accountId.hashCode()
        result = 31 * result + destinationId.hashCode()
        result = 31 * result + source.hashCode()
        result = 31 * result + System.identityHashCode(device)
        result = 31 * result + System.identityHashCode(files)
        result = 31 * result + System.identityHashCode(transfers)
        return result
    }
}

private fun List<GalleryItem>.excludingBinned(keys: Set<String>, uris: Set<String>, clouds: Set<String>) = filter {
    BinPolicy.libraryVisible(it.key, it.deviceUri, it.cloud?.key, keys, uris, clouds)
}

@Composable
@SuppressLint("NewApi")
internal fun PhotosScreen(vm: VaultViewModel, auth: AuthState, onConnect: () -> Unit, onCloudFile: (CloudFileEntity) -> Unit, selectionModeRequested: Boolean = false, onSelectionModeHandled: () -> Unit = {}, freeUpWorkflowRequested: Boolean = false, onFreeUpWorkflowHandled: () -> Unit = {}) {
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    val fileIndex by vm.filesSnapshot.collectAsStateWithLifecycle()
    val files = fileIndex.items
    val filesLoaded = fileIndex.loaded
    val contentMatches by vm.galleryContentMatches.collectAsStateWithLifecycle()
    val indexedTransfers by vm.galleryTransfers.collectAsStateWithLifecycle()
    val transfers = remember(indexedTransfers, auth.accountId) { indexedTransfers.filter { it.transfer.accountId == auth.accountId } }
    val albums by vm.albums.collectAsStateWithLifecycle()
    val binnedMedia by vm.binnedMedia.collectAsStateWithLifecycle()
    val highlightedAction by vm.highlightedMediaAction.collectAsStateWithLifecycle()
    val freeSpace by vm.freeSpace.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val context = LocalContext.current
    // "source" is now controlled from Collections; Photos tab always shows All
    var source by rememberSaveable { mutableStateOf("All") }
    // 0 = Photos timeline, 1 = Collections
    var photosTab by rememberSaveable { mutableIntStateOf(0) }
    var viewer by remember { mutableStateOf<GalleryItem?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var suppressClickKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectionModeRequested) { if (selectionModeRequested) { selectionMode = true; onSelectionModeHandled() } }
    val selection = remember { GallerySelectionModel() }
    val selectionSummary by selection.summary.collectAsStateWithLifecycle()
    var showFreeSpaceReview by remember { mutableStateOf(false) }
    var showAddToAlbum by remember { mutableStateOf(false) }
    var showCreateAlbum by remember { mutableStateOf(false) }
    var pendingFreeUpWorkflow by remember { mutableStateOf(false) }
    var freeUpRefreshReady by remember { mutableStateOf(false) }
    var freeUpScanStarted by remember { mutableStateOf(false) }
    var shareInProgress by remember { mutableStateOf(false) }
    fun exitSelection() {
        selection.clear()
        selectionMode = false
        vm.highlightedMediaAction.value = null
    }
    LaunchedEffect(photosTab) { if (photosTab != 0) exitSelection() }
    DisposableEffect(Unit) { onDispose { exitSelection(); vm.thumbnailWindow("photos", emptyList()) } }
    LaunchedEffect(auth.accountId) { viewer = null; vm.closeMedia(); exitSelection() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.loadDevicePhotos() }
    val mediaAccess by vm.mediaAccess.collectAsStateWithLifecycle()
    val mediaIndexState by vm.mediaIndexState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.loadDevicePhotos() }
    val destinationId = vm.destination.value?.id ?: 0L
    val cloudByKey = remember(files) { files.associateBy { it.key } }
    val verifiedContentByUri = remember(contentMatches, files, cloudByKey, auth.accountId, destinationId) {
        val matchesFromHash = contentMatches.mapNotNull { (key, photo) ->
            cloudByKey[key]?.takeIf { it.accountId == auth.accountId && it.chatId == destinationId }
                ?.let { photo.uri to it }
        }
        val matchesFromDownloaded = files.filter {
            it.accountId == auth.accountId && it.chatId == destinationId && GalleryLocalCopyPolicy.isDeviceMediaUri(it.localPath)
        }.map { it.localPath!! to it }
        (matchesFromHash + matchesFromDownloaded).groupBy({ it.first }, { it.second }).mapValues { it.value.first() }
    }
    val galleryDevice = remember(device, contentMatches) { (device + contentMatches.values).distinctBy { it.uri } }
    val binnedKeys = remember(binnedMedia) { binnedMedia.map { it.mediaKey }.toSet() }
    val binnedUris = remember(binnedMedia) { binnedMedia.mapNotNull { it.deviceUri }.toSet() }
    val binnedClouds = remember(binnedMedia) { binnedMedia.mapNotNull { it.cloudKey }.toSet() }
    // Scope readiness to the actual input data too. Account/destination alone can match an older
    // snapshot while MediaStore or the Room file query is still publishing its first result.
    val galleryScope = GallerySnapshotScope(auth.accountId, destinationId, source, galleryDevice, files, transfers)
    var gallerySnapshot by remember { mutableStateOf(GallerySnapshot()) }
    LaunchedEffect(files, galleryDevice, verifiedContentByUri, source, transfers, auth.accountId, destinationId, binnedKeys, binnedUris, binnedClouds) {
        gallerySnapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        android.os.Trace.beginSection("TeleVault.Gallery.build")
        try {
        fun build(includeCloud: Boolean, includeLocal: Boolean): List<GalleryItem> {
            val cloud = if (!includeCloud) emptyList() else files.filter { it.mimeType.startsWith("image/") || it.mimeType.startsWith("video/") }.map {
                // Only MediaStore content URIs are user-visible device media. Private retained
                // downloads are valid viewer sources, but must not inflate the device count.
                val localUri = it.localPath?.takeIf(GalleryLocalCopyPolicy::isDeviceMediaUri)
                GalleryItem(
                    it.key,
                    it.name,
                    localUri ?: it.localPath?.let { path ->
                        if (path.startsWith("file://")) Uri.parse(path).path?.let(::File) else File(path)
                    },
                    it.createdAt,
                    it.mimeType.startsWith("video/"),
                    if (localUri != null) "Device & cloud" else "Stored in cloud",
                    cloud = it,
                    deviceUri = null,
                    size = it.size
                )
            }
            val cloudByIdentity = files.associateBy { it.id to it.size }
            val uploadsBySourceUri = GalleryReconciliation.indexUploads(auth.accountId, destinationId, transfers)
            val localAssociations = if (!includeLocal) emptyList() else galleryDevice.map { photo ->
                val association = GalleryReconciliation.associateIndexed(auth.accountId, destinationId, photo, uploadsBySourceUri, cloudByKey, cloudByIdentity, verifiedContentByUri[photo.uri])
                val transfer = association.transfer
                val confirmed = association.cloud
                association to GalleryItem(photo.uri, photo.name, photo.uri, photo.createdAt, photo.mimeType.startsWith("video/"),
                    when { confirmed != null -> "Device & cloud"; transfer?.state == "FAILED" -> "Backup failed"; transfer != null && transfer.state !in setOf("COMPLETED", "CANCELLED") -> "Backing up"; association.changedSinceBackup -> "Changed since backup"; else -> "On device" }, cloud = confirmed, deviceUri = photo.uri, size = photo.size)
            }
            val matched = GalleryReconciliation.matchedCloudKeys(localAssociations.map { it.first })
            return (cloud.filter { it.key !in matched } + localAssociations.map { it.second }).sortedByDescending { it.createdAt }
                .excludingBinned(binnedKeys, binnedUris, binnedClouds)
        }
        val library = build(includeCloud = true, includeLocal = true)
        val gallery = when (source) {
            "Device" -> build(includeCloud = false, includeLocal = true)
            "Cloud" -> build(includeCloud = true, includeLocal = false)
            else -> library
        }
        val positions = gallery.withIndex().associate { it.value.key to it.index }
        GallerySnapshot(
            scope = galleryScope,
            items = gallery,
            library = library,
            selectables = gallery.map(GalleryItem::selectable),
            positions = positions,
            sections = gallery.groupBy { month(it.createdAt) }.toList(),
            photosByUri = galleryDevice.associateBy { it.uri },
        )
        } finally { android.os.Trace.endSection() }
        }
    }
    val gallerySnapshotCurrent = gallerySnapshot.scope == galleryScope
    // Keep the last completed snapshot visible while a same-account gallery update is assembled.
    // A new account, destination, or source still waits for its own snapshot to avoid data leaks.
    val galleryReady = gallerySnapshot.scope?.canDisplayFor(auth.accountId, destinationId, source) == true &&
        filesLoaded && mediaIndexState != VaultViewModel.MediaIndexState.LOADING
    val gallery = gallerySnapshot.items
    val libraryItems = gallerySnapshot.library
    val gallerySelectables = gallerySnapshot.selectables
    val galleryPositions = gallerySnapshot.positions
    val gallerySections = gallerySnapshot.sections
    val localPhotoByUri = gallerySnapshot.photosByUri
    val cloudMediaCount = remember(libraryItems) { libraryItems.count { it.cloud != null } }
    val deviceMediaCount = remember(libraryItems) { libraryItems.count { it.deviceUri != null } }
    LaunchedEffect(gallerySnapshot.scope, gallerySelectables, localPhotoByUri) {
        selection.updateMedia(gallerySelectables, localPhotoByUri) { month(it.createdAt) }
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(gridState, gallery, photosTab) {
        if (photosTab != 0) {
            vm.thumbnailWindow("photos", emptyList())
            return@LaunchedEffect
        }
        var lastThumbnailVisibleKeys: List<String>? = null
        snapshotFlow {
            val visibleItems = gridState.layoutInfo.visibleItemsInfo
            Triple(visibleItems.firstOrNull()?.key as? String, visibleItems.lastOrNull()?.key as? String, gridState.isScrollInProgress)
        }.distinctUntilChanged().collectLatest { (_, _, scrolling) ->
            val visible = gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
            val positions = visible.mapNotNull(galleryPositions::get)
            if (positions.isEmpty()) {
                if (!lastThumbnailVisibleKeys.isNullOrEmpty()) {
                    vm.thumbnailWindow("photos", emptyList())
                    lastThumbnailVisibleKeys = emptyList()
                }
                return@collectLatest
            }
            val first = (positions.min() - 6).coerceAtLeast(0)
            val last = (positions.max() + 6).coerceAtMost(gallery.size - 1)
            val thumbnailFiles = gallery.subList(first, last + 1).asSequence()
                .filter { it.deviceUri == null }.mapNotNull { it.cloud }.distinctBy { it.key }.toList()
            if (lastThumbnailVisibleKeys != visible) {
                vm.thumbnailWindow("photos", thumbnailFiles, visible.toSet())
                lastThumbnailVisibleKeys = visible
            }
            // Hashing local bytes can compete with visible image decoding. Let scrolling settle;
            // collector cancellation immediately resumes reconciliation when the window is stable.
            if (source != "Cloud" && !scrolling) {
                kotlinx.coroutines.delay(180)
                val visibleItems = visible.mapNotNull { key -> galleryPositions[key]?.let(gallery::getOrNull) }
                val localCandidates = visibleItems.filter { it.deviceUri != null && it.cloud == null }.mapNotNull { it.deviceUri?.let(localPhotoByUri::get) }
                val cloudCandidates = visibleItems.filter { it.deviceUri == null }.mapNotNull { it.cloud }
                vm.reconcileGalleryWindow(localCandidates, cloudCandidates, files, auth.accountId, destinationId)
            }
        }
    }
    LaunchedEffect(freeUpWorkflowRequested) {
        if (freeUpWorkflowRequested) {
            pendingFreeUpWorkflow = true
            freeUpRefreshReady = false
            freeUpScanStarted = false
            photosTab = 0
            source = "All"
            onFreeUpWorkflowHandled()
        }
    }
    LaunchedEffect(pendingFreeUpWorkflow) {
        if (!pendingFreeUpWorkflow) return@LaunchedEffect
        if (!vm.refreshDevicePhotosForFreeUp()) {
            vm.message.value = "Device media could not be refreshed, so Free up space was not started. Check photo access and try again."
            pendingFreeUpWorkflow = false
            return@LaunchedEffect
        }
        freeUpRefreshReady = true
    }
    LaunchedEffect(pendingFreeUpWorkflow, freeUpRefreshReady, galleryDevice, auth.step, destinationId, mediaIndexState, galleryReady, gallerySnapshotCurrent) {
        if (!pendingFreeUpWorkflow) return@LaunchedEffect
        if (auth.step != AuthStep.READY || destinationId == 0L) {
            vm.message.value = "Connect Telegram and choose your private storage before freeing space."
            pendingFreeUpWorkflow = false
            return@LaunchedEffect
        }
        if (!freeUpRefreshReady) return@LaunchedEffect
        if (!galleryReady || !gallerySnapshotCurrent || mediaIndexState == VaultViewModel.MediaIndexState.LOADING) return@LaunchedEffect
        if (mediaIndexState == VaultViewModel.MediaIndexState.FAILED) {
            vm.message.value = "Device media could not be loaded, so free up space was not started. Check photo access and try again."
            pendingFreeUpWorkflow = false
            return@LaunchedEffect
        }
        vm.cancelFreeUpScan()
        vm.highlightedMediaAction.value = VaultViewModel.MediaAction.FreeUpSpace
        val visibleLocalPhotos = gallerySelectables.asSequence()
            .mapNotNull { selectable -> selectable.deviceUri?.let(localPhotoByUri::get) }
            .distinctBy(DevicePhoto::uri)
            .toList()
        vm.scanFreeUpSpace(files, visibleLocalPhotos)
        freeUpScanStarted = true
    }
    LaunchedEffect(pendingFreeUpWorkflow, freeSpace.scanning, freeSpace.eligible, freeUpScanStarted, gallerySnapshot.scope, galleryScope) {
        if (!pendingFreeUpWorkflow || !freeUpScanStarted || freeSpace.scanning) return@LaunchedEffect
        // Do not report an empty scan or apply selection if gallery inputs changed while it ran.
        // The scan-start effect will rerun once the corresponding gallery snapshot is current.
        if (gallerySnapshot.scope != galleryScope) return@LaunchedEffect
        pendingFreeUpWorkflow = false
        val eligibleUris = freeSpace.eligible.map { it.photo.uri }
        if (eligibleUris.isEmpty()) {
            vm.message.value = "No local items can be freed safely. Cloud-only files and unverified backups were left unselected."
            vm.highlightedMediaAction.value = null
            return@LaunchedEffect
        }
        val eligibleKeys = gallerySelectables.asSequence()
            .filter { it.deviceUri != null && it.deviceUri in eligibleUris }
            .map(GallerySelectable::key)
            .toList()
        if (eligibleKeys.size != eligibleUris.distinct().size) {
            vm.message.value = "Eligible media changed in Photos while it was being checked. Refresh the gallery and try again."
            vm.highlightedMediaAction.value = null
            return@LaunchedEffect
        }
        selectionMode = true
        selection.updateMediaAndSelect(gallerySelectables, localPhotoByUri, eligibleKeys) { month(it.createdAt) }
        vm.highlightedMediaAction.value = VaultViewModel.MediaAction.FreeUpSpace
    }

    Box(Modifier.fillMaxSize()) {
        // Main content area – either timeline or collections
        if (photosTab == 1) {
            // Collections tab
            CollectionsScreen(
                vm = vm,
                albums = albums,
                totalMediaCount = libraryItems.size,
                cloudMediaCount = cloudMediaCount,
                deviceMediaCount = deviceMediaCount,
                binnedCount = binnedMedia.size,
                galleryItems = libraryItems,
                onSelectCategory = { category ->
                    source = category
                    photosTab = 0
                },
                onOpenViewer = { viewer = it },
                onBackToPhotos = { photosTab = 0 },
                modifier = Modifier.fillMaxSize().padding(bottom = 80.dp),
            )
        } else {
            // Photos timeline
            Box(Modifier.fillMaxSize()) {
              Column(Modifier.matchParentSize()) {
                // Active category filter chip — only shown when a non-All filter is active
                if (source != "All") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Photos",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FilterChip(
                            selected = true,
                            onClick = { source = "All" },
                            label = { Text(source) },
                            trailingIcon = { Icon(Icons.Default.Close, "Remove filter", Modifier.size(16.dp)) },
                        )
                    }
                }
                // Permission prompt only shown when no access at all
                if (!mediaAccess.any) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Default.PhotoLibrary, null, Modifier.size(20.dp))
                            Text("Grant library access to see device photos.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                permission.launch(when {
                                    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                                    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                                    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                                })
                            }) { Text("Allow access") }
                        }
                    }
                }
                if (!galleryReady || gallery.isEmpty() && mediaIndexState == VaultViewModel.MediaIndexState.LOADING) {
                    LazyVerticalGrid(
                        modifier = Modifier.weight(1f),
                        columns = GridCells.Adaptive(110.dp),
                        contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        // The loaded grid starts with a full-width 64dp month/year heading.
                        // Keep the loading tiles on the same rows as the eventual media cells.
                        item(span = { GridItemSpan(maxLineSpan) }, contentType = "month-header-placeholder") {
                            Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Surface(Modifier.width(132.dp).height(20.dp), shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {}
                            }
                        }
                        items(12) {
                            Surface(
                                modifier = Modifier.aspectRatio(1f),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(3.dp),
                            ) {}
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                    }
                } else if (gallery.isEmpty()) {
                    EmptyState(Icons.Default.PhotoLibrary, "No photos to show",
                        when {
                            mediaIndexState == VaultViewModel.MediaIndexState.FAILED -> "Device photos could not be loaded. Check photo access and try again."
                            !mediaAccess.any -> "Allow photo library access to see your device photos."
                            else -> "No photos or videos found."
                        },
                        Modifier.weight(1f), action = {
                        if (auth.step != AuthStep.READY) OutlinedButton(onClick = onConnect) { Text("Connect Telegram") }
                    })
                } else {
                    Row(Modifier.weight(1f)) {
                        LazyVerticalGrid(
                            state = gridState,
                            modifier = Modifier.weight(1f).pointerInput(galleryPositions, gallery.size) {
                                var lastSelectedKey: String? = null
                                fun itemAt(position: Offset): String? = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                    position.x >= info.offset.x && position.x < info.offset.x + info.size.width &&
                                        position.y >= info.offset.y && position.y < info.offset.y + info.size.height
                                }?.key as? String
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { position ->
                                        selectionMode = true
                                        val key = itemAt(position)?.takeIf(galleryPositions::containsKey)
                                        suppressClickKey = key
                                        lastSelectedKey = key?.also(selection::selectKey)
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val key = itemAt(change.position)?.takeIf(galleryPositions::containsKey)
                                        if (key != null && key != lastSelectedKey) {
                                            selectionMode = true
                                            selection.selectKey(key)
                                            lastSelectedKey = key
                                        }
                                    },
                                    onDragEnd = {
                                        val key = suppressClickKey
                                        scope.launch {
                                            kotlinx.coroutines.delay(150)
                                            if (suppressClickKey == key) suppressClickKey = null
                                        }
                                    },
                                    onDragCancel = { suppressClickKey = null },
                                )
                            },
                            columns = GridCells.Adaptive(110.dp),
                            contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = if (selectionMode) 160.dp else 96.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            gallerySections.forEach { (month, items) ->
                                item(span = { GridItemSpan(maxLineSpan) }, key = "month:$month", contentType = "month-header") {
                                    val monthSelection by selection.groupState(month).collectAsStateWithLifecycle()
                                    Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(month, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                        if (selectionMode && monthSelection.totalCount > 0) TextButton(onClick = {
                                            val totalSelected = selection.summary.value.selectedCount
                                            if (monthSelection.allSelected && monthSelection.selectedCount == totalSelected && GallerySelection.shouldExitAfterDeselect(totalSelected)) exitSelection()
                                            else scope.launch { selection.toggleGroup(month) }
                                        }) { Text(if (monthSelection.allSelected) "Deselect all" else "Select all${if (monthSelection.selectedCount > 0) " · ${monthSelection.selectedCount}/${monthSelection.totalCount}" else ""}") }
                                    }
                                }
                                items(items, key = { it.key }, contentType = { "media" }) { item ->
                                    DisposableEffect(item.key) { onDispose { selection.releaseItemState(item.key) } }
                                    val selectedFlow = remember(item.key) { selection.itemState(item.key) }
                                    val selected by selectedFlow.collectAsStateWithLifecycle()
                                    val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                                    val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(PhotosThumbnailState.UiState()) })
                                    val image = item.deviceUri ?: thumbnail.path
                                    var imageFailed by remember(image) { mutableStateOf(false) }
                                    Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainer).combinedClickable(
                                        onClick = {
                                            if (suppressClickKey == item.key) {
                                                suppressClickKey = null
                                            } else if (selectionMode) {
                                                if (selected && GallerySelection.shouldExitAfterDeselect(selection.summary.value.selectedCount)) exitSelection()
                                                else selection.toggle(item.key)
                                            }
                                            else viewer = item
                                        },
                                        onLongClick = null
                                    )) {
                                        val thumbnailError = thumbnail.error
                                        if (image != null) AsyncImage(
                                            model = image,
                                            contentDescription = item.name,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop,
                                            onState = { imageFailed = it is AsyncImagePainter.State.Error },
                                        )
                                        else Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image, null, Modifier.align(Alignment.Center).size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (thumbnailError != null || imageFailed) {
                                            Surface(Modifier.align(Alignment.TopEnd).padding(4.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = .96f), shape = RoundedCornerShape(6.dp)) {
                                                Row(Modifier.padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Default.BrokenImage, "Preview unavailable", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
                                                    Text("Preview error", Modifier.padding(start = 3.dp).widthIn(max = 52.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer, maxLines = 1)
                                                    IconButton(onClick = { item.cloud?.let(vm::retryThumbnail) ?: vm.loadDevicePhotos() }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Refresh, "Retry preview", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onErrorContainer) }
                                                }
                                            }
                                        }
                                        val storageIndicator = MediaStatusPolicy.storageIndicator(
                                            hasLocal = item.deviceUri != null,
                                            hasVerifiedCloud = item.cloud != null
                                        )
                                        if (storageIndicator == MediaStorageIndicator.CLOUD || item.isVideo) {
                                            Surface(Modifier.align(Alignment.BottomStart).padding(4.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = .94f), shape = RoundedCornerShape(4.dp)) {
                                                Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    if (storageIndicator == MediaStorageIndicator.CLOUD) {
                                                        Icon(Icons.Default.CloudDone, if (item.deviceUri != null) "Verified cloud backup" else "Stored in cloud", Modifier.size(14.dp))
                                                    }
                                                    if (item.isVideo) Icon(Icons.Default.PlayArrow, "Video", Modifier.size(14.dp))
                                                }
                                            }
                                        }
                                        if (selected) {
                                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = .22f)))
                                            Surface(Modifier.align(Alignment.TopEnd).padding(7.dp), shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary) { Icon(Icons.Default.Check, "Selected", Modifier.padding(4.dp).size(18.dp), tint = MaterialTheme.colorScheme.onPrimary) }
                                        }
                                    }
                                }
                            }
                        }
                        GalleryScrollbar(gridState, Modifier.fillMaxHeight().width(16.dp).padding(vertical = 4.dp))
                    }
                }
            }
            }
        }

        // Floating Photos/Collections navigation bar
        val navBarInsets = WindowInsets.navigationBars.asPaddingValues()
        AnimatedVisibility(
            visible = !selectionMode,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Box(
                modifier = Modifier.padding(bottom = maxOf(navBarInsets.calculateBottomPadding(), 8.dp) + 8.dp, start = 16.dp, end = 16.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    tonalElevation = 8.dp,
                    shadowElevation = 6.dp,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf("Photos" to Icons.Default.PhotoLibrary, "Collections" to Icons.Default.FolderSpecial).forEachIndexed { index, (label, icon) ->
                            val selected = photosTab == index
                            Surface(
                                onClick = { photosTab = index },
                                shape = RoundedCornerShape(50),
                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.height(40.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(icon, null, Modifier.size(18.dp))
                                    Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }
                    }
                }
            }
        }
        MediaActionDrawer(
            visible = selectionMode && photosTab == 0,
            selection = selection,
            highlighted = highlightedAction,
            addEnabled = selectionSummary.selectedCount > 0,
            freeUpEnabled = selectionSummary.selectedCount > 0,
            binEnabled = selectionSummary.selectedCount > 0,
            downloadEnabled = selectionSummary.selectedCount > 0,
            shareEnabled = selectionSummary.selectedCount > 0 && !shareInProgress,
            onAddToAlbum = { vm.highlightedMediaAction.value = VaultViewModel.MediaAction.AddToAlbum; showAddToAlbum = true },
            onFreeUpSpace = {
                vm.highlightedMediaAction.value = VaultViewModel.MediaAction.FreeUpSpace
                scope.launch {
                    if (!filesLoaded) {
                        vm.message.value = "Wait for the cloud index to finish loading before verifying local backups."
                        return@launch
                    }
                    val photos = selection.selectedPhotos()
                    if (photos.isEmpty()) vm.message.value = "Free up space only removes verified local copies. Select backed-up device items."
                    else { vm.scanFreeUpSpace(files, photos); showFreeSpaceReview = true }
                }
            },
            onBin = {
                vm.highlightedMediaAction.value = VaultViewModel.MediaAction.Bin
                scope.launch {
                    val selected = selection.selectedItems()
                    if (selected.isEmpty()) return@launch
                    vm.moveToBin(selected.map { item ->
                        BinnedMediaEntity(UUID.randomUUID().toString(), auth.accountId, destinationId, item.key, item.deviceUri, item.cloudKey, item.name, item.mimeType.ifBlank { if (item.isVideo) "video/*" else "image/*" }, item.size, item.createdAt, item.isVideo)
                    })
                    exitSelection()
                }
            },
            onDownload = {
                vm.highlightedMediaAction.value = VaultViewModel.MediaAction.Download
                scope.launch {
                    val selected = selection.selectedItems()
                    val filesToDownload = selected.mapNotNull { item ->
                        val cloud = item.cloudKey?.let { key -> files.firstOrNull { file -> file.key == key } }
                        cloud?.takeIf { item.deviceUri == null }
                    }
                    if (filesToDownload.isEmpty()) vm.message.value = "Selected items are already on this device or not stored in cloud."
                    else {
                        vm.downloadAll(filesToDownload)
                        exitSelection()
                    }
                }
            },
            onShare = {
                scope.launch {
                    val selected = selection.selectedItems()
                    if (selected.isEmpty() || shareInProgress) return@launch
                    shareInProgress = true
                    try {
                        val uris = selected.map { item ->
                            item.deviceUri?.toUri() ?: item.cloudKey?.let { key ->
                                val cloud = files.firstOrNull { it.key == key }
                                    ?: error("A selected cloud item is unavailable. Refresh the cloud index and try again.")
                                vm.prepareShareUri(cloud)
                            } ?: error("A selected item is unavailable to share.")
                        }
                        val mimeTypes = selected.mapNotNull { it.mimeType.substringBefore('/').takeIf(String::isNotBlank) }.distinct()
                        val mimeType = if (mimeTypes.size == 1) "${mimeTypes.single()}/*" else "*/*"
                        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
                            .setType(mimeType)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (uris.size == 1) send.putExtra(Intent.EXTRA_STREAM, uris.single())
                        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                        val clip = ClipData.newUri(context.contentResolver, "Shared media", uris.first())
                        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                        send.clipData = clip
                        context.startActivity(Intent.createChooser(send, "Share"))
                        exitSelection()
                    } catch (error: Exception) {
                        vm.message.value = error.message ?: "Could not prepare the selected items for sharing."
                    } finally {
                        shareInProgress = false
                    }
                }
            },
            onSelectAll = {
                val summary = selection.summary.value
                if (summary.allSelected && GallerySelection.shouldExitAfterDeselect(summary.selectedCount)) exitSelection()
                else scope.launch { if (summary.allSelected) selection.deselectAll() else selection.selectAll() }
            },
            onCancel = { exitSelection() },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
    // Back while in Collections tab returns to Photos tab instead of exiting the app.
    BackHandler(enabled = photosTab == 1) { photosTab = 0 }
    // Back clears an active category filter before exiting Photos.
    BackHandler(enabled = photosTab == 0 && source != "All" && !selectionMode) { source = "All" }
    BackHandler(enabled = selectionMode) { exitSelection() }

    if (showAddToAlbum) {
        AddToAlbumSelectionDialog(
            albums = albums,
            onDismiss = { showAddToAlbum = false },
            onSelectAlbum = { albumId ->
                showAddToAlbum = false
                scope.launch {
                    val selected = selection.selectedItems()
                    vm.addItemsToAlbum(albumId, selected.map { item ->
                        AlbumItemEntity(UUID.randomUUID().toString(), albumId, item.key, item.deviceUri, item.cloudKey)
                    })
                }
            },
            onCreateNewAlbum = { showAddToAlbum = false; showCreateAlbum = true },
        )
    }
    if (showCreateAlbum) {
        CreateOrRenameAlbumDialog(
            initialName = "",
            isRename = false,
            onDismiss = { showCreateAlbum = false },
            onConfirm = { name ->
                showCreateAlbum = false
                scope.launch {
                    val selected = selection.selectedItems()
                    vm.createAlbum(name, selected.map { item ->
                        AlbumItemEntity(UUID.randomUUID().toString(), "", item.key, item.deviceUri, item.cloudKey)
                    })
                }
            },
        )
    }

    GalleryFreeSpaceReview(
        vm = vm,
        visible = showFreeSpaceReview,
        onDismiss = { showFreeSpaceReview = false },
        onOperationFinished = { exitSelection() },
    )
    viewer?.let { selected ->
        val initial = gallery.indexOfFirst { it.key == selected.key }.coerceAtLeast(0)
        PhotoViewer(gallery, initial, vm, onDismiss = { viewer = null }, onDownload = { file -> viewer = null; onCloudFile(file) }, onBackup = { uri -> viewer = null; vm.upload(listOf(uri.toUri())) })
    }
}


@Composable
private fun GalleryFreeSpaceButton(selection: GallerySelectionModel, state: kotlinx.coroutines.flow.StateFlow<VaultViewModel.FreeSpaceState>, onStart: () -> Unit) {
    val summary by selection.summary.collectAsStateWithLifecycle()
    val freeSpace by state.collectAsStateWithLifecycle()
    if (summary.selectedCount == 0) return
    Button(onClick = onStart, enabled = !freeSpace.scanning,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Icon(Icons.Default.CleaningServices, null); Spacer(Modifier.width(8.dp)); Text("Free up space · ${humanSize(summary.selectedBytes)}")
    }
}

@Composable
private fun GalleryFreeSpaceReview(
    vm: VaultViewModel,
    visible: Boolean,
    onDismiss: () -> Unit,
    onOperationFinished: () -> Unit,
) {
    if (!visible) return
    val state by vm.freeSpace.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        scope.launch {
            try {
                vm.finishFreeUpDeletion(result.resultCode == Activity.RESULT_OK)
            } finally {
                onOperationFinished()
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (state.scanning) vm.cancelFreeUpScan(); onDismiss() },
        title = { Text(if (state.scanning) "Verifying selected media" else "Review free up space") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.scanning) {
                    LinearProgressIndicator(progress = { if (state.total > 0) state.scanned.toFloat() / state.total else 0f }, Modifier.fillMaxWidth())
                    Text("Verified ${state.scanned} of ${state.total} selected items")
                    Text("No other library items are being checked.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("${state.total} selected · ${state.eligible.size} eligible · ${humanSize(state.eligible.sumOf { it.photo.size })} estimated reclaimable")
                    Text("${state.skipped} skipped. Skipped files will remain untouched.")
                    state.eligible.take(100).forEach { item -> Text("${item.photo.name} · ${humanSize(item.photo.size)}", style = MaterialTheme.typography.bodySmall) }
                    if (state.eligible.size > 100) Text("Showing the first 100 of ${state.eligible.size} eligible items. Android deletion consent runs in groups of up to 100.", style = MaterialTheme.typography.bodySmall)
                    state.skipReasons.forEach { (reason, count) -> Text("$count · ${reason.userLabel}", style = MaterialTheme.typography.bodySmall) }
                    Text("Only local originals are removed. Telegram copies stay in your channel. Cloud-only media may need downloading again to view offline.", style = MaterialTheme.typography.bodySmall)
                    state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            if (state.scanning) TextButton(onClick = { vm.cancelFreeUpScan(); onDismiss() }) { Text("Cancel verification") }
            else if (state.eligible.isNotEmpty()) TextButton(onClick = { confirmDelete = true }) { Text("Review ${state.eligible.size} eligible") }
            else TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = { if (!state.scanning) TextButton(onClick = onDismiss) { Text("Back") } },
    )
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("Remove verified local originals?") },
        text = { Text("TeleVault will recheck each item immediately before requesting Android deletion consent. Up to 100 items are processed in this consent batch. Cloud files and unselected items are not deleted.") },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            scope.launch {
                try {
                    val uris = vm.prepareFreeUpDeletion()
                    if (Build.VERSION.SDK_INT >= 30) {
                        val request = createMediaDeleteRequest(context, uris)
                        deleteConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    } else error("Android deletion consent is unavailable on this version.")
                } catch (error: Exception) { vm.message.value = error.message ?: "Selected items were left untouched." }
            }
        }) { Text("Continue to Android") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

@Composable
private fun GalleryScrollbar(state: LazyGridState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.firstVisibleItemIndex to state.isScrollInProgress }
            .collectLatest { (_, scrolling) ->
                if (scrolling) visible = true
                else if (!dragging) {
                    kotlinx.coroutines.delay(900)
                    visible = false
                }
            }
    }
    val thumbAlpha = animateFloatAsState(if (visible || dragging) 1f else .28f, label = "Gallery scrollbar fade")
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .7f)
    val thumbColor = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier
        .pointerInput(state) {
            detectDragGestures(
                onDragStart = { dragging = true; visible = true },
                onDragEnd = { dragging = false },
                onDragCancel = { dragging = false },
                onDrag = { change, _ ->
                    change.consume()
                    val info = state.layoutInfo
                    val total = info.totalItemsCount
                    val shown = info.visibleItemsInfo.size.coerceAtLeast(1)
                    val track = size.height.toFloat()
                    val fraction = if (total <= 0) 1f else (shown.toFloat() / total).coerceIn(.06f, 1f)
                    val thumb = track * fraction
                    val next = ((change.position.y - thumb / 2) / (track - thumb).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    scope.launch { state.scrollToItem(((total - shown).coerceAtLeast(0) * next).toInt()) }
                }
            )
        }) {
        val info = state.layoutInfo
        val total = info.totalItemsCount
        val shown = info.visibleItemsInfo.size.coerceAtLeast(1)
        val fraction = if (total <= shown) 0f else state.firstVisibleItemIndex.toFloat() / (total - shown).coerceAtLeast(1)
        val thumbFraction = if (total <= 0) 1f else (shown.toFloat() / total).coerceIn(.06f, 1f)
        val thumbWidth = 10.dp.toPx()
        val trackWidth = 3.dp.toPx()
        val thumbHeight = (size.height * thumbFraction).coerceAtLeast(28.dp.toPx()).coerceAtMost(size.height)
        val thumbTop = (size.height - thumbHeight) * fraction
        drawRoundRect(trackColor.copy(alpha = trackColor.alpha * thumbAlpha.value), Offset((size.width - trackWidth) / 2, 0f), androidx.compose.ui.geometry.Size(trackWidth, size.height), CornerRadius(trackWidth / 2))
        drawRoundRect(thumbColor.copy(alpha = (if (dragging) .95f else .72f) * thumbAlpha.value),
            Offset((size.width - thumbWidth) / 2, thumbTop), androidx.compose.ui.geometry.Size(thumbWidth, thumbHeight), CornerRadius(thumbWidth / 2))
    }
}

internal fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
private val monthFormatter = ThreadLocal<SimpleDateFormat>()
private fun month(value: Long): String {
    val formatter = monthFormatter.get() ?: SimpleDateFormat("MMMM yyyy", Locale.getDefault()).also(monthFormatter::set)
    return formatter.format(Date(value))
}
