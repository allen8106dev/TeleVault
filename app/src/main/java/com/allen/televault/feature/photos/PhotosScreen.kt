package com.allen.televault.feature.photos

import com.allen.televault.core.common.pageEntrance
import androidx.compose.ui.zIndex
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
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import androidx.navigation.compose.*
import coil3.compose.AsyncImage
import coil3.SingletonImageLoader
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

internal data class GalleryItem(val key: String, val name: String, val uri: Any?, val createdAt: Long, val isVideo: Boolean, val status: String, val cloud: CloudFileEntity? = null, val deviceUri: String? = null, val size: Long = 0, val mimeType: String = cloud?.mimeType.orEmpty(), val devicePhoto: DevicePhoto? = null) {
    val isGif get() = mimeType.equals("image/gif", true) || name.endsWith(".gif", true)
    fun selectable() = GallerySelectable(key, size, createdAt, isVideo, deviceUri, cloud?.key, name, mimeType)
}

private val emptyThumbnail = PhotosThumbnailState.UiState()

private data class GallerySnapshot(
    val scope: GallerySnapshotScope? = null,
    val items: List<GalleryItem> = emptyList(),
    val library: List<GalleryItem> = emptyList(),
    val selectables: List<GallerySelectable> = emptyList(),
    val positions: Map<String, Int> = emptyMap(),
    val sections: List<Pair<String, List<GalleryItem>>> = emptyList(),
    val memories: List<Pair<Int, List<GalleryItem>>> = emptyList(),
    val photosByUri: Map<String, DevicePhoto> = emptyMap(),
    val cloudByKey: Map<String, CloudFileEntity> = emptyMap(),
    val device: List<DevicePhoto> = emptyList(),
    val cloudCount: Int = 0,
    val deviceCount: Int = 0,
    val exclusions: List<Set<String>> = emptyList(),
) {
    val timelineMonths = TimelineMonths(sections)
}

internal class GallerySnapshotScope(
    private val accountId: Long,
    private val destinationId: Long,
    private val source: String,
    private val device: List<DevicePhoto>,
    private val files: List<CloudFileEntity>,
    private val transfers: List<GalleryTransferRecord>,
    private val contentMatches: Map<String, DevicePhoto> = emptyMap(),
) {
    fun canDisplayFor(accountId: Long, destinationId: Long, source: String): Boolean =
        this.accountId == accountId && this.destinationId == destinationId && this.source == source

    // Input lists are immutable snapshots; identity avoids walking a large gallery on every
    // Compose recomposition while still invalidating readiness whenever a source emits a new list.
    override fun equals(other: Any?): Boolean = other is GallerySnapshotScope &&
        accountId == other.accountId && destinationId == other.destinationId && source == other.source &&
        device === other.device && files === other.files && transfers === other.transfers && contentMatches === other.contentMatches

    override fun hashCode(): Int {
        var result = accountId.hashCode()
        result = 31 * result + destinationId.hashCode()
        result = 31 * result + source.hashCode()
        result = 31 * result + System.identityHashCode(device)
        result = 31 * result + System.identityHashCode(files)
        result = 31 * result + System.identityHashCode(transfers)
        result = 31 * result + System.identityHashCode(contentMatches)
        return result
    }
}

private fun List<GalleryItem>.excludingBinned(keys: Set<String>, uris: Set<String>, clouds: Set<String>) = filter {
    BinPolicy.libraryVisible(it.key, it.deviceUri, it.cloud?.key, keys, uris, clouds)
}

@Composable
@SuppressLint("NewApi")
internal fun PhotosScreen(vm: VaultViewModel, auth: AuthState, onConnect: () -> Unit, onCloudFile: (CloudFileEntity) -> Unit, selectionModeRequested: Boolean = false, onSelectionModeHandled: () -> Unit = {}, freeUpWorkflowRequested: Boolean = false, onFreeUpWorkflowHandled: () -> Unit = {}, onAddPhotos: (() -> Unit)? = null) {
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    val selectedDestination by vm.destination.collectAsStateWithLifecycle()
    val destinationId = selectedDestination?.id ?: 0L
    val fileIndex by vm.filesSnapshot.collectAsStateWithLifecycle()
    // The Room query is scoped. Reject a stale snapshot in constant time during account changes.
    val files = if (fileIndex.loadedFor(auth.accountId, destinationId)) fileIndex.items else emptyList()
    val filesLoaded = fileIndex.loadedFor(auth.accountId, destinationId)
    val contentMatches by vm.galleryContentMatches.collectAsStateWithLifecycle()
    val indexedTransfers by vm.galleryTransfers.collectAsStateWithLifecycle()
    val transfers = indexedTransfers
    val albums by vm.albums.collectAsStateWithLifecycle()
    val binnedMedia by vm.binnedMedia.collectAsStateWithLifecycle()
    val highlightedAction by vm.highlightedMediaAction.collectAsStateWithLifecycle()
    val freeSpace by vm.freeSpace.collectAsStateWithLifecycle()
    val mediaRefreshFailed by vm.mediaIndexRefreshFailed.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val scrubbing = remember(gridState) { mutableStateOf(false) }
    val context = LocalContext.current
    val imageLoader = remember(context) { SingletonImageLoader.get(context) }
    val tileColor = MaterialTheme.colorScheme.surfaceContainer
    val tilePlaceholder = remember(tileColor) { ColorPainter(tileColor) }
    val hapticView = androidx.compose.ui.platform.LocalView.current
    // "source" is now controlled from Collections; Photos tab always shows All
    var source by rememberSaveable { mutableStateOf("All") }
    var query by rememberSaveable { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var mediaType by rememberSaveable { mutableStateOf("All") }
    var zoomMode by rememberSaveable { mutableIntStateOf(1) }
    val columns = PhotoBrowsePolicy.columns(zoomMode)
    var memoryViewer by remember(auth.accountId, destinationId) { mutableStateOf<List<GalleryItem>>(emptyList()) }
    val today = java.time.LocalDate.now()
    val filterScope = "$source|$searchQuery|$mediaType|$today"
    LaunchedEffect(query) { kotlinx.coroutines.delay(180); searchQuery = query }
    // 0 = Photos timeline, 1 = Collections
    var photosTab by rememberSaveable { mutableIntStateOf(0) }
    var peopleVisible by rememberSaveable(auth.accountId, destinationId) { mutableStateOf(false) }
    var initialPersonId by rememberSaveable(auth.accountId, destinationId) { mutableStateOf<String?>(null) }
    var searchVisible by rememberSaveable(auth.accountId, destinationId) { mutableStateOf(false) }
    var searchCategory by rememberSaveable { mutableStateOf("All") }
    val peoplePageState = rememberSaveableStateHolder()
    var viewer by remember(auth.accountId, destinationId) { mutableStateOf<GalleryItem?>(null) }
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
    var freeUpScanId by remember { mutableStateOf<Long?>(null) }
    var selectionScan by remember { mutableStateOf<VaultViewModel.FreeSpaceState?>(null) }
    var shareInProgress by remember { mutableStateOf(false) }
    fun exitSelection() {
        selection.clear()
        selectionScan = null
        freeUpScanId = null
        selectionMode = false
        vm.highlightedMediaAction.value = null
    }
    LaunchedEffect(photosTab) { if (photosTab != 0) exitSelection() }
    DisposableEffect(Unit) { onDispose { exitSelection(); vm.cancelFreeUpScan(); vm.thumbnailWindow("photos", emptyList()) } }
    LaunchedEffect(auth.accountId, selectedDestination?.id) {
        showFreeSpaceReview = false
        viewer = null; memoryViewer = emptyList(); vm.closeMedia(); exitSelection()
        pendingFreeUpWorkflow = false
        freeUpScanId = null
        vm.cancelFreeUpScan()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.loadDevicePhotos() }
    val mediaAccess by vm.mediaAccess.collectAsStateWithLifecycle()
    val mediaIndexState by vm.mediaIndexState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.loadDevicePhotos() }
    val binnedKeys = remember(binnedMedia) { binnedMedia.map { it.mediaKey }.toSet() }
    val binnedUris = remember(binnedMedia) { binnedMedia.mapNotNull { it.deviceUri }.toSet() }
    val binnedClouds = remember(binnedMedia) { binnedMedia.mapNotNull { it.cloudKey }.toSet() }
    val binScope = remember(binnedKeys, binnedUris, binnedClouds) { listOf(binnedKeys, binnedUris, binnedClouds) }
    // Scope readiness to the actual input data too. Account/destination alone can match an older
    // snapshot while MediaStore or the Room file query is still publishing its first result.
    val galleryScope = GallerySnapshotScope(auth.accountId, destinationId, filterScope, device, files, transfers, contentMatches)
    var gallerySnapshot by remember { mutableStateOf(GallerySnapshot()) }
    LaunchedEffect(galleryScope, binnedKeys, binnedUris, binnedClouds) {
        // Catalog/backup updates must not replace the grid's anchors during a drag or fling.
        // Account/destination/filter changes and Bin exclusions bypass this wait.
        val deferUpdate = gallerySnapshot.scope?.canDisplayFor(auth.accountId, destinationId, filterScope) == true &&
            gallerySnapshot.exclusions == binScope
        if (deferUpdate) snapshotFlow { gridState.isScrollInProgress || scrubbing.value }.first { !it }
        val nextSnapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        android.os.Trace.beginSection("TeleVault.Gallery.build")
        try {
        val cloudByKey = files.associateBy { it.key }
        val verifiedContentByUri = buildMap {
            contentMatches.forEach { (key, photo) ->
                cloudByKey[key]?.takeIf { it.accountId == auth.accountId && it.chatId == destinationId }
                    ?.let { putIfAbsent(photo.uri, it) }
            }
            files.forEach { file ->
                file.localPath?.takeIf(GalleryLocalCopyPolicy::isDeviceMediaUri)?.let { putIfAbsent(it, file) }
            }
        }
        val galleryDevice = (device + contentMatches.values).distinctBy { it.uri }
        val cloudByIdentity = files.associateBy { it.id to it.size }
        val uploadsBySourceUri = GalleryReconciliation.indexUploads(auth.accountId, destinationId, transfers)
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
            val localAssociations = if (!includeLocal) emptyList() else galleryDevice.map { photo ->
                val association = GalleryReconciliation.associateIndexed(auth.accountId, destinationId, photo, uploadsBySourceUri, cloudByKey, cloudByIdentity, verifiedContentByUri[photo.uri])
                val transfer = association.transfer
                val confirmed = association.cloud
                association to GalleryItem(photo.uri, photo.name, photo.uri, photo.createdAt, photo.mimeType.startsWith("video/"),
                    when { confirmed != null -> "Device & cloud"; transfer?.state == "FAILED" -> "Backup failed"; transfer != null && transfer.state !in setOf("COMPLETED", "CANCELLED") -> "Backing up"; association.changedSinceBackup -> "Changed since backup"; else -> "On device" }, cloud = confirmed, deviceUri = photo.uri, size = photo.size, mimeType = photo.mimeType, devicePhoto = photo)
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
        }.filter { item ->
            (mediaType == "All" || item.isVideo == (mediaType == "Videos")) &&
                PhotoDiscovery.matches(item.name, item.createdAt, item.isVideo, searchQuery)
        }
        val positions = gallery.withIndex().associate { it.value.key to it.index }
        GallerySnapshot(
            scope = galleryScope,
            items = gallery,
            library = library,
            selectables = gallery.map(GalleryItem::selectable),
            positions = positions,
            sections = gallery.groupBy { month(it.createdAt) }.toList(),
            memories = library.mapNotNull { item -> PhotoDiscovery.memoryYear(item.createdAt, today)?.let { it to item } }
                .groupBy({ it.first }, { it.second }).toList().sortedByDescending { it.first },
            photosByUri = galleryDevice.associateBy { it.uri },
            cloudByKey = cloudByKey,
            device = galleryDevice,
            cloudCount = library.count { it.cloud != null },
            deviceCount = library.count { it.deviceUri != null },
            exclusions = binScope,
        )
        } finally { android.os.Trace.endSection() }
        }
        if (deferUpdate) snapshotFlow { gridState.isScrollInProgress || scrubbing.value }.first { !it }
        gallerySnapshot = nextSnapshot
    }
    val gallerySnapshotCurrent = gallerySnapshot.scope == galleryScope && gallerySnapshot.exclusions == binScope
    // Keep the last completed snapshot visible while a same-account gallery update is assembled.
    // A new account, destination, or source still waits for its own snapshot to avoid data leaks.
    val snapshotScopeMatches = gallerySnapshot.scope?.canDisplayFor(auth.accountId, destinationId, filterScope) == true
    val galleryReady = snapshotScopeMatches &&
        filesLoaded && mediaIndexState != VaultViewModel.MediaIndexState.LOADING
    val gallery = if (snapshotScopeMatches) gallerySnapshot.items else emptyList()
    val libraryItems = if (snapshotScopeMatches) gallerySnapshot.library else emptyList()
    val gallerySelectables = if (snapshotScopeMatches) gallerySnapshot.selectables else emptyList()
    val galleryPositions = if (snapshotScopeMatches) gallerySnapshot.positions else emptyMap()
    val gallerySections = gallerySnapshot.sections
    val localPhotoByUri = gallerySnapshot.photosByUri
    val cloudByKey = if (snapshotScopeMatches) gallerySnapshot.cloudByKey else emptyMap()
    val galleryDevice = if (snapshotScopeMatches) gallerySnapshot.device else device
    val cloudMediaCount = if (snapshotScopeMatches) gallerySnapshot.cloudCount else 0
    val deviceMediaCount = if (snapshotScopeMatches) gallerySnapshot.deviceCount else 0
    LaunchedEffect(gallerySnapshot.scope, gallerySelectables, localPhotoByUri) {
        selection.updateMedia(gallerySelectables, localPhotoByUri) { month(it.createdAt) }
    }
    val scope = rememberCoroutineScope()
    val freeUpSelectionEnabled by produceState(false, selectionSummary, gallerySnapshot, auth, destinationId,
        filesLoaded, mediaRefreshFailed, freeUpScanId, selectionScan, freeSpace.scanning) {
        value = false
        if (selectionSummary.selectedCount == 0 || freeSpace.scanning || !filesLoaded || mediaRefreshFailed ||
            auth.step != AuthStep.READY || Build.VERSION.SDK_INT < 30) return@produceState
        val selectedItems = selection.selectedItems()
        val covered = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            selectionScan?.coversSelection(freeUpScanId, selectedItems, localPhotoByUri, cloudByKey, auth.accountId, destinationId) == true
        }
        value = covered || selectedItems.isNotEmpty() && selectedItems.all { item ->
            vm.canOfferFreeUpSpace(item.deviceUri?.let(localPhotoByUri::get), item.cloudKey?.let(cloudByKey::get))
        }
    }
    LaunchedEffect(gridState, gallery, files, localPhotoByUri, photosTab, peopleVisible, searchVisible, columns) {
        if (photosTab != 0 || peopleVisible || searchVisible) {
            vm.thumbnailWindow("photos", emptyList())
            return@LaunchedEffect
        }
        launch {
            snapshotFlow {
                val items = gridState.layoutInfo.visibleItemsInfo
                Triple(items.firstOrNull()?.key, items.lastOrNull()?.key, gridState.isScrollInProgress || scrubbing.value)
            }.map { (first, last, scrolling) -> if (scrolling) null else first to last }
                .distinctUntilChanged().collectLatest { settled ->
                if (settled == null) {
                    // Reconciliation launches its own jobs. Cancel them explicitly when the
                    // next gesture starts so hashing cannot continue competing with decoding.
                    vm.reconcileGalleryWindow(emptyList(), emptyList(), files, auth.accountId, destinationId)
                } else if (source != "Cloud") {
                    kotlinx.coroutines.delay(300)
                    val visibleItems = gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                        (info.key as? String)?.let(galleryPositions::get)?.let(gallery::getOrNull)
                    }
                    val localCandidates = visibleItems.filter { it.deviceUri != null && it.cloud == null }
                        .mapNotNull { it.deviceUri?.let(localPhotoByUri::get) }
                    val cloudCandidates = visibleItems.filter { it.deviceUri == null }.mapNotNull { it.cloud }
                    vm.reconcileGalleryWindow(localCandidates, cloudCandidates, files, auth.accountId, destinationId)
                }
            }
        }
        var lastThumbnailFiles: List<String>? = null
        var lastThumbnailVisibleKeys: Set<String>? = null
        snapshotFlow {
            val visibleItems = gridState.layoutInfo.visibleItemsInfo
            Triple(visibleItems.firstOrNull()?.key as? String, visibleItems.lastOrNull()?.key as? String,
                gridState.isScrollInProgress || scrubbing.value)
        }.distinctUntilChanged().collectLatest { (_, _, moving) ->
            // A fling may cross multiple rows per frame. Draw warm tiles immediately, and
            // coalesce cloud requests until the same range survives a few frames.
            if (moving) kotlinx.coroutines.delay(48)
            val visible = gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
            val positions = visible.mapNotNull(galleryPositions::get)
            if (positions.isEmpty()) {
                if (lastThumbnailFiles == null || !lastThumbnailFiles.isNullOrEmpty()) {
                    vm.thumbnailWindow("photos", emptyList())
                    lastThumbnailFiles = emptyList()
                    lastThumbnailVisibleKeys = emptySet()
                }
                return@collectLatest
            }
            val radius = columns * if (moving) 1 else 4
            val first = (positions.min() - radius).coerceAtLeast(0)
            val last = (positions.max() + radius).coerceAtMost(gallery.size - 1)
            val thumbnailFiles = gallery.subList(first, last + 1).asSequence()
                .filter { it.deviceUri == null && (!moving || it.cachedPreview(imageLoader) == null) }
                .mapNotNull { it.cloud }.distinctBy { it.key }.toList()
            val thumbnailKeys = thumbnailFiles.map { it.key }
            val visibleCloudKeys = if (moving) emptySet() else positions.asSequence().mapNotNull(gallery::getOrNull)
                .filter { it.deviceUri == null }.mapNotNull { it.cloud?.key }.toSet()
            // Device-only rows have no Telegram thumbnail work. Avoid rebuilding all
            // consumers' cloud request windows for every such row during a fling.
            if (lastThumbnailFiles != thumbnailKeys || lastThumbnailVisibleKeys != visibleCloudKeys) {
                vm.thumbnailWindow("photos", thumbnailFiles, visibleCloudKeys)
                lastThumbnailFiles = thumbnailKeys
                lastThumbnailVisibleKeys = visibleCloudKeys
            }
            // Skip fast flings. collectLatest cancels stale preloads on a jump or reversal.
            if (Build.VERSION.SDK_INT >= 29) {
                if (!moving) kotlinx.coroutines.delay(90L)
                for (index in nearbyPhotos(positions.min(), positions.max(), gallery.size, columns,
                    forward = !gridState.lastScrolledBackward, moving = moving)) {
                    val item = gallery[index]
                    val uri = item.deviceUri ?: continue
                    if (item.devicePhoto != null && item.cachedPreview(imageLoader) == null)
                        imageLoader.execute(item.previewRequest(context, uri))
                }
            }
        }
    }
    LaunchedEffect(freeUpWorkflowRequested) {
        if (freeUpWorkflowRequested) {
            pendingFreeUpWorkflow = true
            freeUpRefreshReady = false
            freeUpScanId = null
            photosTab = 0
            source = "All"
            query = ""
            searchQuery = ""
            mediaType = "All"
            onFreeUpWorkflowHandled()
        }
    }
    LaunchedEffect(pendingFreeUpWorkflow) {
        if (!pendingFreeUpWorkflow) return@LaunchedEffect
        if (freeUpScanId != null) return@LaunchedEffect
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
        if (freeUpScanId != null) return@LaunchedEffect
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
        freeUpScanId = vm.scanFreeUpSpace(files, visibleLocalPhotos)
    }
    LaunchedEffect(pendingFreeUpWorkflow, freeSpace, freeUpScanId, gallerySnapshot.scope, galleryScope) {
        // Compose may still hold the previous scan's idle/empty state immediately after
        // starting a new scan. Only consume a terminal result from this exact request.
        if (!pendingFreeUpWorkflow || !freeSpace.finishedScan(freeUpScanId)) return@LaunchedEffect
        // Do not report an empty scan or apply selection if gallery inputs changed while it ran.
        // Wait for the corresponding gallery snapshot before mapping verified URIs to tiles.
        if (gallerySnapshot.scope != galleryScope) return@LaunchedEffect
        val eligibleUris = freeSpace.eligible.mapTo(hashSetOf()) { it.photo.uri }
        if (eligibleUris.isEmpty()) {
            pendingFreeUpWorkflow = false
            vm.message.value = if (freeSpace.result != "Analysis complete.") freeSpace.result
                else "No local items can be freed safely. Cloud-only files and unverified backups were left unselected."
            vm.highlightedMediaAction.value = null
            return@LaunchedEffect
        }
        val eligibleKeys = gallerySelectables.asSequence()
            .filter { it.deviceUri != null && it.deviceUri in eligibleUris }
            .map(GallerySelectable::key)
            .toList()
        if (eligibleKeys.size != eligibleUris.size) {
            pendingFreeUpWorkflow = false
            vm.message.value = "Eligible media changed in Photos while it was being checked. Refresh the gallery and try again."
            vm.highlightedMediaAction.value = null
            return@LaunchedEffect
        }
        selection.updateMediaAndSelect(gallerySelectables, localPhotoByUri, eligibleKeys) { month(it.createdAt) }
        // Keep the source scan while reviewing a subset, including when verification is cancelled.
        selectionScan = freeSpace
        // This effect is keyed by pendingFreeUpWorkflow. Clear it only after the
        // suspending selection update, otherwise recomposition cancels our own work.
        selectionMode = true
        vm.highlightedMediaAction.value = VaultViewModel.MediaAction.FreeUpSpace
        pendingFreeUpWorkflow = false
    }

    Box(Modifier.fillMaxSize().pageEntrance(peopleVisible to photosTab)) {
        // Main content area – either timeline or collections
        if (peopleVisible) {
            peoplePageState.SaveableStateProvider("people:${auth.accountId}:$destinationId") {
                PeopleScreen(vm, libraryItems, onBack = { peopleVisible = false; initialPersonId = null }, onPhoto = { memoryViewer = listOf(it) }, onConnect = onConnect, initialPersonId = initialPersonId)
            }
        } else if (photosTab == 1) {
            // Collections tab
            peoplePageState.SaveableStateProvider("collections:${auth.accountId}:$destinationId") {
            CollectionsScreen(
                vm = vm,
                albums = albums,
                totalMediaCount = libraryItems.size,
                cloudMediaCount = cloudMediaCount,
                deviceMediaCount = deviceMediaCount,
                binnedCount = binnedMedia.size,
                galleryItems = libraryItems,
                onOpenViewer = { memoryViewer = listOf(it) },
                onOpenPeople = { initialPersonId = it; peopleVisible = true },
                onBackToPhotos = { photosTab = 0 },
                modifier = Modifier.fillMaxSize().padding(bottom = 80.dp),
            )
            }
        } else {
            // Photos timeline
            Box(Modifier.fillMaxSize()) {
              Column(Modifier.matchParentSize()) {
                if (pendingFreeUpWorkflow) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (freeSpace.scanId == freeUpScanId && freeSpace.total > 0)
                            "Checking ${freeSpace.scanned} of ${freeSpace.total}" else "Checking backed up device media…",
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { pendingFreeUpWorkflow = false; vm.cancelFreeUpScan(); vm.highlightedMediaAction.value = null }) { Text("Cancel") }
                    }
                }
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
                if (gallery.isEmpty() && (!galleryReady || mediaIndexState == VaultViewModel.MediaIndexState.LOADING)) {
                    LazyVerticalGrid(
                        modifier = Modifier.weight(1f),
                        columns = GridCells.Fixed(columns),
                        contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = 16.dp),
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
                    EmptyState(Icons.Default.PhotoLibrary, if (searchQuery.isNotBlank() || mediaType != "All") "No matching photos" else "No photos to show",
                        when {
                            searchQuery.isNotBlank() || mediaType != "All" -> "Try another name or date, or change the media filter."
                            mediaIndexState == VaultViewModel.MediaIndexState.FAILED -> "Device photos could not be loaded. Check photo access and try again."
                            !mediaAccess.any -> "Allow photo library access to see your device photos."
                            else -> "No photos or videos found."
                        },
                        Modifier.weight(1f), action = {
                        if (searchQuery.isNotBlank() || mediaType != "All") OutlinedButton(onClick = { query = ""; mediaType = "All" }) { Text("Clear filters") }
                        else if (mediaIndexState == VaultViewModel.MediaIndexState.FAILED) OutlinedButton(onClick = vm::loadDevicePhotos) { Text("Try again") }
                        else if (auth.step != AuthStep.READY) OutlinedButton(onClick = onConnect) { Text("Connect Telegram") }
                    })
                } else {
                        // Keep the row in place so selection never moves a different tile under the finger.
                        val showMemories = source == "All" && searchQuery.isBlank() &&
                            mediaType == "All" && gallerySnapshot.memories.isNotEmpty()
                        PhotosTimelineGrid(
                            state = gridState,
                            scrubbing = scrubbing,
                            months = gallerySnapshot.timelineMonths,
                            hasMemories = showMemories,
                            modifier = Modifier.weight(1f),
                            gridModifier = Modifier.photoGridPinch(zoomMode, { zoomMode = it }, enabled = !selectionMode).pointerInput(galleryPositions, gallery.size) {
                                kotlinx.coroutines.coroutineScope {
                                    var pressOrigin: Offset? = null
                                    var finger = Offset.Zero
                                    var session: DragSelectionSession? = null
                                    var scrolling: kotlinx.coroutines.Job? = null
                                    val edge = 72.dp.toPx()
                                    fun itemAt(position: Offset): String? = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                        position.x >= info.offset.x && position.x < info.offset.x + info.size.width &&
                                            position.y >= info.offset.y && position.y < info.offset.y + info.size.height
                                    }?.key as? String
                                    fun extend(position: Offset) {
                                        itemAt(position)?.let(galleryPositions::get)?.let { session?.move(it) }
                                    }
                                    fun dragTo(position: Offset) {
                                        // Ignore small movements during a long press, including presses near an edge.
                                        val origin = pressOrigin
                                        if (origin != null && (position - origin).getDistance() < viewConfiguration.touchSlop) return
                                        pressOrigin = null
                                        finger = position
                                        extend(position)
                                        if (scrolling?.isActive == true || dragScrollFraction(position.y, size.height.toFloat(), edge) == 0f) return
                                        scrolling = launch {
                                            var previous = withFrameNanos { it }
                                            while (session != null) {
                                                val now = withFrameNanos { it }
                                                val speed = dragScrollFraction(finger.y, size.height.toFloat(), edge)
                                                val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(.05f)
                                                previous = now
                                                if (speed == 0f || gridState.scrollBy(speed * 900.dp.toPx() * seconds) == 0f) break
                                                extend(Offset(finger.x.coerceIn(0f, size.width - 1f), finger.y.coerceIn(0f, size.height - 1f)))
                                            }
                                        }
                                    }
                                    fun stop() { scrolling?.cancel(); scrolling = null; pressOrigin = null; session = null }
                                    try {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { position ->
                                                val key = itemAt(position)?.takeIf(galleryPositions::containsKey)
                                                suppressClickKey = key
                                                if (key != null) {
                                                    selectionMode = true
                                                    hapticView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                                    session = DragSelectionSession(galleryPositions.getValue(key), { gallery[it].key }, selection::isSelected, selection::setSelected)
                                                    pressOrigin = position
                                                }
                                            },
                                            onDrag = { change, _ ->
                                                if (session != null) { change.consume(); dragTo(change.position) }
                                            },
                                            onDragEnd = {
                                                stop()
                                                val key = suppressClickKey
                                                scope.launch { kotlinx.coroutines.delay(150); if (suppressClickKey == key) suppressClickKey = null }
                                            },
                                            onDragCancel = { stop(); suppressClickKey = null },
                                        )
                                    } finally { stop() }
                                }
                            },
                            columns = GridCells.Fixed(columns),
                            contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = if (selectionMode) 160.dp else 96.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (showMemories) {
                                item(key = "memories", span = { GridItemSpan(maxLineSpan) }, contentType = "memories") {
                                    MemoryStrip(gallerySnapshot.memories, vm, enabled = !selectionMode, onOpen = { memoryViewer = it })
                                }
                            }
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
                                    val selected = if (selectionMode) {
                                        DisposableEffect(item.key) { onDispose { selection.releaseItemState(item.key) } }
                                        val selectedFlow = remember(item.key) { selection.itemState(item.key) }
                                        selectedFlow.collectAsStateWithLifecycle().value
                                    } else false
                                    // A cache hit needs neither a lifecycle observer nor an image-loader job.
                                    val pixels = remember(item, imageLoader) { item.cachedPreview(imageLoader)?.asImageBitmap() }
                                    val thumbnail = if (pixels == null && item.deviceUri == null && item.cloud != null) {
                                        val thumbnailFlow = remember(item.cloud.key) { vm.thumbnailState(item.cloud.key) }
                                        thumbnailFlow.collectAsStateWithLifecycle().value
                                    } else emptyThumbnail
                                    val image = item.deviceUri ?: thumbnail.path
                                    var imageFailed by remember(image) { mutableStateOf(false) }
                                    val fit = zoomMode == 2
                                    val scale = if (fit) ContentScale.Fit else ContentScale.Crop
                                    val aspect = when {
                                        !fit -> 1f
                                        pixels != null -> pixels.width.toFloat() / pixels.height
                                        else -> naturalMediaAspect(item, image, true)
                                    }
                                    Box(photoTileTransition(columns, aspect).clickable(
                                        onClick = {
                                            if (suppressClickKey == item.key) {
                                                suppressClickKey = null
                                            } else if (selectionMode) {
                                                if (selected && GallerySelection.shouldExitAfterDeselect(selection.summary.value.selectedCount)) exitSelection()
                                                else selection.toggle(item.key)
                                            }
                                            else viewer = item
                                        },
                                    )) {
                                        if (item.isGif) Surface(Modifier.zIndex(1f).align(Alignment.BottomStart).padding(4.dp),
                                            color = Color.Black.copy(alpha = .65f), shape = RoundedCornerShape(4.dp)) {
                                            Text("GIF", Modifier.padding(horizontal = 5.dp, vertical = 2.dp), color = Color.White,
                                                style = MaterialTheme.typography.labelSmall)
                                        }
                                        val thumbnailError = thumbnail.error
                                        if (pixels != null) Image(pixels, item.name, Modifier.fillMaxSize(), contentScale = scale)
                                        else if (image != null) AsyncImage(
                                            model = galleryThumbnailModel(item, image),
                                            contentDescription = item.name,
                                            modifier = Modifier.fillMaxSize(),
                                            placeholder = tilePlaceholder,
                                            contentScale = scale,
                                            onError = { imageFailed = true },
                                            onSuccess = { imageFailed = false },
                                        )
                                        else Box(Modifier.fillMaxSize().background(tileColor), contentAlignment = Alignment.Center) {
                                            Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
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
                                            Row(Modifier.align(Alignment.BottomStart).padding(4.dp)
                                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(4.dp)).padding(4.dp),
                                                horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                                                if (storageIndicator == MediaStorageIndicator.CLOUD) {
                                                    Icon(Icons.Default.CloudDone, if (item.deviceUri != null) "Verified cloud backup" else "Stored in cloud", Modifier.size(14.dp))
                                                }
                                                if (item.isVideo) Icon(Icons.Default.PlayArrow, "Video", Modifier.size(14.dp))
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
                }
            }
            }
        }

        AnimatedVisibility(visible = searchVisible && !peopleVisible,
            enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.matchParentSize().zIndex(2f)) {
            peoplePageState.SaveableStateProvider("search:${auth.accountId}:$destinationId") {
            PhotoSearchScreen(vm, libraryItems, searchCategory,
                onBack = { searchVisible = false }, onPeople = { initialPersonId = it; peopleVisible = true },
                onPhoto = { memoryViewer = listOf(it) })
            }
        }
        // Floating Photos/Collections navigation bar
        val navBarInsets = WindowInsets.navigationBars.asPaddingValues()
        AnimatedVisibility(
            visible = !selectionMode && !peopleVisible && !searchVisible,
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
                        FilledTonalIconButton(onClick = { searchCategory = "All"; searchVisible = true }, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Default.Search, "Search photos")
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
            freeUpEnabled = freeUpSelectionEnabled && !freeSpace.scanning,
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
    // Back clears an active category filter before exiting Photos.
    BackHandler(enabled = photosTab == 0 && source != "All" && !selectionMode && !peopleVisible && !searchVisible) { source = "All" }
    BackHandler(enabled = selectionMode) { exitSelection() }
    BackHandler(enabled = !selectionMode && !peopleVisible && !searchVisible && (query.isNotEmpty() || mediaType != "All")) { query = ""; mediaType = "All" }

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
        val initial = galleryPositions[selected.key] ?: 0
        PhotoViewer(gallery, initial, vm, onDismiss = { viewer = null }, onDownload = { file -> viewer = null; onCloudFile(file) }, onBackup = { uri -> viewer = null; vm.upload(listOf(uri.toUri())) })
    }
    if (memoryViewer.isNotEmpty()) PhotoViewer(memoryViewer, 0, vm,
        onDismiss = { memoryViewer = emptyList() },
        onDownload = { file -> memoryViewer = emptyList(); onCloudFile(file) },
        onBackup = { uri -> memoryViewer = emptyList(); vm.upload(listOf(uri.toUri())) })
}

@Composable
private fun MemoryStrip(memories: List<Pair<Int, List<GalleryItem>>>, vm: VaultViewModel, enabled: Boolean, onOpen: (List<GalleryItem>) -> Unit) {
    val covers = remember(memories) { memories.take(8).map { it.second.first() } }
    DisposableEffect(covers) {
        vm.thumbnailWindow("memories", covers.filter { it.deviceUri == null }.mapNotNull { it.cloud })
        onDispose { vm.thumbnailWindow("memories", emptyList()) }
    }
    Column(Modifier.padding(vertical = 12.dp)) {
        Text("On this day", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Rediscover moments from your library", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
        val memoriesScroll = androidx.compose.foundation.lazy.rememberLazyListState()
        com.allen.televault.core.common.TrackScrolling(memoriesScroll)
        val context = LocalContext.current
        val screen = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
        LaunchedEffect(covers, screen, memoriesScroll) {
            snapshotFlow { memoriesScroll.firstVisibleItemIndex to memoriesScroll.isScrollInProgress }
                .collectLatest { (_, moving) ->
                    if (moving) return@collectLatest
                    kotlinx.coroutines.delay(250)
                    com.allen.televault.core.common.InteractiveWorkBudget.shared.awaitIdle()
                    val loader = SingletonImageLoader.get(context)
                    val side = displaySide(screen.width, screen.height, detail = false)
                    // Only the first two visible local stills. Never fetch a cloud original here.
                    for (info in memoriesScroll.layoutInfo.visibleItemsInfo.take(2)) {
                        val cover = covers.getOrNull(info.index) ?: continue
                        if (!cover.isVideo && !cover.isGif && cover.deviceUri != null)
                            loader.execute(cover.displayRequest(context, cover.deviceUri, side))
                    }
                }
        }
        androidx.compose.foundation.lazy.LazyRow(state = memoriesScroll, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(memories.take(8), key = { it.first }) { (year, items) ->
                val cover = items.first()
                val thumbnail = remember(cover.cloud?.key) { cover.cloud?.let { vm.thumbnailState(it.key) } }
                val state = thumbnail?.collectAsStateWithLifecycle()?.value
                Surface(onClick = { onOpen(items) }, enabled = enabled, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.width(156.dp)) {
                    Column {
                        Box(Modifier.fillMaxWidth().height(112.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                            AsyncImage(model = galleryThumbnailModel(cover, cover.deviceUri ?: state?.path), contentDescription = "Memories from $year", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Text("On this day, $year", Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp), style = MaterialTheme.typography.titleSmall)
                        Text("${items.size} moments", Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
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
internal fun GalleryFreeSpaceReview(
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
    var preparing by remember { mutableStateOf(false) }
    var preparationError by remember { mutableStateOf<String?>(null) }
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        scope.launch {
            try {
                vm.finishFreeUpDeletion(result.resultCode == Activity.RESULT_OK)
            } finally {
                preparing = false
                onOperationFinished()
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!preparing) { if (state.scanning) vm.cancelFreeUpScan(); onDismiss() } },
        title = { Text(if (state.scanning) "Verifying selected media" else "Review free up space") },
        text = {
            Column(Modifier.verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    preparationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            if (state.scanning) TextButton(onClick = { vm.cancelFreeUpScan(); onDismiss() }) { Text("Cancel verification") }
            else if (preparing) Text("Rechecking originals...")
            else if (state.eligible.isNotEmpty()) TextButton(onClick = { confirmDelete = true }) { Text("Review ${state.eligible.size} eligible") }
            else TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = { if (!state.scanning && !preparing) TextButton(onClick = onDismiss) { Text("Back") } },
    )
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("Remove verified local originals?") },
        text = { Text("TeleVault will recheck each item immediately before requesting Android deletion consent. Up to 100 items are processed in this consent batch. Cloud files and unselected items are not deleted.") },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            preparing = true
            preparationError = null
            scope.launch {
                try {
                    val uris = vm.prepareFreeUpDeletion()
                    if (Build.VERSION.SDK_INT >= 30) {
                        val request = createMediaDeleteRequest(context, uris)
                        deleteConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    } else error("Android deletion consent is unavailable on this version.")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    preparing = false
                    preparationError = error.message ?: "Selected items were left untouched."
                }
            }
        }) { Text("Continue to Android") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

internal fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
private val monthFormatter = ThreadLocal<SimpleDateFormat>()
private fun month(value: Long): String {
    val formatter = monthFormatter.get() ?: SimpleDateFormat("MMMM yyyy", Locale.getDefault()).also(monthFormatter::set)
    return formatter.format(Date(value))
}
