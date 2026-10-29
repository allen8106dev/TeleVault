package com.allen.televault.core.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.content.Intent
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import android.widget.VideoView
import android.widget.MediaController
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.navigation.compose.*
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.allen.televault.BuildConfig
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.Preferences
import com.allen.televault.data.preferences.BackupPreferences
import com.allen.televault.data.repository.BackupCooldown
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.BackupControlAction
import com.allen.televault.feature.home.BackupPresentation
import com.allen.televault.feature.home.mediaViewProgressText
import com.allen.televault.feature.home.supportsInAppMediaViewer
import com.allen.televault.feature.home.isVideo
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.account.AccountProfileButton
import com.allen.televault.feature.account.AccountPanelOverlay
import com.allen.televault.feature.collections.CollectionsScreen
import com.allen.televault.feature.collections.AddToAlbumSelectionDialog
import com.allen.televault.feature.collections.CreateOrRenameAlbumDialog
import com.allen.televault.feature.photos.MediaActionDrawer
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class DrawerTab(val route: String, val label: String, val icon: ImageVector)
private val drawerTabs = listOf(
    DrawerTab("photos", "Photos", Icons.Default.PhotoLibrary),
    DrawerTab("files", "Files", Icons.Default.Folder),
    DrawerTab("backup", "Backup", Icons.Default.Backup),
    DrawerTab("settings", "Settings", Icons.Default.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeleVaultApp(vm: VaultViewModel, prefs: Preferences) {
    if (!prefs.onboarded) { Onboarding(vm::completeOnboarding); return }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "photos"
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val indexedFiles by vm.files.collectAsStateWithLifecycle()
    val managedFolders by vm.folders.collectAsStateWithLifecycle()
    val files = remember(indexedFiles, auth.accountId, destination?.id) { indexedFiles.filter { it.accountId == auth.accountId && it.chatId == destination?.id } }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val accountInfo by vm.accountInfo.collectAsStateWithLifecycle()
    var showAccountPanel by rememberSaveable { mutableStateOf(false) }
    var requestPhotosSelectionMode by rememberSaveable { mutableStateOf(false) }
    var requestFreeUpWorkflow by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<CloudFileEntity?>(null) }
    var driveViewerFile by remember { mutableStateOf<CloudFileEntity?>(null) }
    var saving by remember { mutableStateOf<CloudFileEntity?>(null) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    LaunchedEffect(auth.accountId, destination?.id) { driveViewerFile = null }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = saving; saving = null
        if (uri != null && file != null) vm.export(file, uri)
    }
    fun navigateDrawer(tabRoute: String) {
        scope.launch { drawerState.close() }
        nav.navigate(tabRoute) { popUpTo(nav.graph.startDestinationId) { saveState = true }; restoreState = true; launchSingleTop = true }
    }
    fun settings() { navigateDrawer("settings") }
    fun uploadAllowed(): Boolean {
        if (auth.step != AuthStep.READY || destination == null) {
            vm.message.value = "Connect Telegram and choose your private storage in Settings first."
            settings(); return false
        }
        return true
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.upload(it) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { vm.upload(it) }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it, duration = SnackbarDuration.Long); vm.message.value = null } }
    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.widthIn(max = 300.dp).safeDrawingPadding()) {
                Spacer(Modifier.height(16.dp))
                Row(modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("TeleVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp)) {
                        Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                drawerTabs.forEach { tab ->
                    NavigationDrawerItem(label = { Text(tab.label, style = MaterialTheme.typography.labelLarge) }, selected = route == tab.route, onClick = { navigateDrawer(tab.route) }, icon = { Icon(tab.icon, contentDescription = tab.label) }, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                }
                Spacer(Modifier.height(16.dp))
            }
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    title = { Text("TeleVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = { IconButton(onClick = { scope.launch { drawerState.open() } }, modifier = Modifier.testTag("hamburger_button")) { Icon(Icons.Default.Menu, contentDescription = "Open navigation drawer") } },
                    actions = { AccountProfileButton(accountInfo = accountInfo, onClick = { showAccountPanel = true }, modifier = Modifier.padding(end = 8.dp)) }
                )
            },
            floatingActionButton = {
                if (route == "files") ExtendedFloatingActionButton(onClick = { if (uploadAllowed()) documents.launch(arrayOf("*/*")) }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Upload files") })
            },
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                NavHost(nav, startDestination = "photos", modifier = Modifier.weight(1f)) {
                    composable("photos") { PhotosScreen(vm, files, auth, onConnect = { settings() }, onCloudFile = { detail = it }, selectionModeRequested = requestPhotosSelectionMode, onSelectionModeHandled = { requestPhotosSelectionMode = false }, freeUpWorkflowRequested = requestFreeUpWorkflow, onFreeUpWorkflowHandled = { requestFreeUpWorkflow = false }) }
                    composable("files") { DriveScreen(files, managedFolders, destination, auth, vm, onConnect = { settings() }, onFile = { file -> onDriveFileSelected(file, showMedia = { detail = null; driveViewerFile = it }, showDetails = { detail = it }) }) }
                    composable("backup") {
                        val indexedTransfers by vm.transfers.collectAsStateWithLifecycle()
                        val transfers = remember(indexedTransfers, auth.accountId) { indexedTransfers.filter { it.accountId == auth.accountId } }
                        BackupScreen(transfers, vm, auth, destination, busy)
                    }
                    composable("settings") { SettingsScreen(vm, prefs, auth, destination, busy) }
                }
            }
        }
        detail?.let { file ->
            val current = files.firstOrNull { it.key == file.key } ?: file
            AlertDialog(onDismissRequest = { detail = null }, icon = { Icon(fileIcon(current.mimeType), null) }, title = { Text(current.name, maxLines = 3, overflow = TextOverflow.Ellipsis) }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${humanSize(current.size)} \u00b7 ${current.mimeType}")
                Text("Stored ${date(current.uploadedAt)}\nPrivate Telegram channel \u00b7 message ${current.messageId}", style = MaterialTheme.typography.bodySmall)
                Text(if (current.folder.isBlank()) "My Drive" else current.folder, style = MaterialTheme.typography.bodySmall)
                Text("SHA-256\n${current.sha256 ?: "Unavailable"}", style = MaterialTheme.typography.labelSmall)
                Button(onClick = { vm.download(current) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(8.dp)); Text("Download & verify") }
                if (current.localPath != null) OutlinedButton(onClick = { vm.open(current) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Open verified file") }
                if (current.localPath != null) OutlinedButton(onClick = { saving = current; export.launch(current.name); detail = null }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Save a verified copy\u2026") }
            } }, confirmButton = { TextButton(onClick = { detail = null }) { Text("Done") } })
        }
        DriveMediaViewerLayer(driveViewerFile, files, vm, onDismiss = { driveViewerFile = null }, onDownload = { selected -> driveViewerFile = null; detail = selected })
        AccountPanelOverlay(visible = showAccountPanel, onDismiss = { showAccountPanel = false }, vm = vm, onNavigateToPhotosAndSelect = { showAccountPanel = false; nav.navigate("photos") { popUpTo(nav.graph.startDestinationId) { saveState = true }; restoreState = true; launchSingleTop = true }; requestFreeUpWorkflow = true; requestPhotosSelectionMode = false }, onNavigateToBackupSettings = { showAccountPanel = false; nav.navigate("backup") { popUpTo(nav.graph.startDestinationId) { saveState = true }; restoreState = true; launchSingleTop = true } })
    }
}


internal fun onDriveFileSelected(file: CloudFileEntity, showMedia: (CloudFileEntity) -> Unit, showDetails: (CloudFileEntity) -> Unit) {
    if (file.supportsInAppMediaViewer()) showMedia(file) else showDetails(file)
}

@Composable
internal fun DriveMediaViewerLayer(
    file: CloudFileEntity?, files: List<CloudFileEntity>, vm: VaultViewModel,
    onDismiss: () -> Unit, onDownload: (CloudFileEntity) -> Unit,
) {
    file ?: return
    val current = files.firstOrNull { it.key == file.key } ?: file
    val isVideo = current.isVideo()
    val item = remember(current, isVideo) {
        GalleryItem(
            current.key,
            current.name,
            current.localPath?.let { path ->
                if (path.startsWith("content://")) path.toUri()
                else if (path.startsWith("file://")) Uri.parse(path).path?.let(::File)
                else File(path)
            },
            current.createdAt,
            isVideo,
            "Stored in cloud",
            cloud = current,
            deviceUri = null,
            size = current.size
        )
    }
    PhotoViewer(listOf(item), 0, vm, onDismiss, onDownload, onBackup = {})
}

@Composable
private fun Onboarding(onFinish: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("Your files.\nYour cloud.", "Powered by your\nTelegram account.", "Back up\nwhat matters.", "Stay in control.")
    val descriptions = listOf("A considered home for your photos, videos, and documents. Familiar to browse. Simple to keep.",
        "Connect your own account and choose a dedicated private channel for your original files.",
        "Choose photos and documents to back up, track each transfer, and recover your library on another device. Automatic backup is optional and can be enabled in Backup.",
        "TeleVault is independent and not affiliated with Telegram. Cloud storage follows Telegram's terms and limits. It is not end-to-end encrypted. Keep another backup of important memories.")
    val icons = listOf(Icons.Default.CloudQueue, Icons.Default.AccountCircle, Icons.Default.Backup, Icons.Default.VerifiedUser)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(28.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("TELEVAULT", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                TextButton(onClick = onFinish) { Text("Skip") }
            }
            AnimatedContent(targetState = page, label = "Onboarding") { index ->
                Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(24.dp)) { Icon(icons[index], null, Modifier.padding(30.dp).size(72.dp), tint = MaterialTheme.colorScheme.primary) }
                    Text(titles[index], style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                    Text(descriptions[index], style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { repeat(4) { index -> Box(Modifier.size(if (index == page) 28.dp else 8.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(if (index == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) } }
                Button(onClick = { if (page < 3) page++ else onFinish() }, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text(if (page == 3) "Get Started" else "Continue"); Spacer(Modifier.width(12.dp)); Icon(Icons.AutoMirrored.Filled.ArrowForward, null) }
            }
        }
    }
}

@Composable
private fun EmptyState(icon: ImageVector, title: String, description: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        action?.invoke()
    }
}

internal data class GalleryItem(val key: String, val name: String, val uri: Any?, val createdAt: Long, val isVideo: Boolean, val status: String, val cloud: CloudFileEntity? = null, val deviceUri: String? = null, val size: Long = 0) {
    fun selectable() = GallerySelectable(key, size, createdAt, isVideo, deviceUri, cloud?.key, name, cloud?.mimeType ?: "")
}

private data class GallerySnapshot(
    val items: List<GalleryItem> = emptyList(),
    val library: List<GalleryItem> = emptyList(),
    val positions: Map<String, Int> = emptyMap(),
    val sections: List<Pair<String, List<GalleryItem>>> = emptyList(),
    val photosByUri: Map<String, DevicePhoto> = emptyMap(),
)

private fun List<GalleryItem>.excludingBinned(keys: Set<String>, uris: Set<String>, clouds: Set<String>) = filter {
    BinPolicy.libraryVisible(it.key, it.deviceUri, it.cloud?.key, keys, uris, clouds)
}

@Composable
@SuppressLint("NewApi")
private fun PhotosScreen(vm: VaultViewModel, files: List<CloudFileEntity>, auth: AuthState, onConnect: () -> Unit, onCloudFile: (CloudFileEntity) -> Unit, selectionModeRequested: Boolean = false, onSelectionModeHandled: () -> Unit = {}, freeUpWorkflowRequested: Boolean = false, onFreeUpWorkflowHandled: () -> Unit = {}) {
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    val contentMatches by vm.galleryContentMatches.collectAsStateWithLifecycle()
    val indexedTransfers by vm.galleryTransfers.collectAsStateWithLifecycle()
    val transfers = remember(indexedTransfers, auth.accountId) { indexedTransfers.filter { it.transfer.accountId == auth.accountId } }
    val albums by vm.albums.collectAsStateWithLifecycle()
    val binnedMedia by vm.binnedMedia.collectAsStateWithLifecycle()
    val highlightedAction by vm.highlightedMediaAction.collectAsStateWithLifecycle()
    val freeSpace by vm.freeSpace.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    // "source" is now controlled from Collections; Photos tab always shows All
    var source by rememberSaveable { mutableStateOf("All") }
    // 0 = Photos timeline, 1 = Collections
    var photosTab by rememberSaveable { mutableIntStateOf(0) }
    var viewer by remember { mutableStateOf<GalleryItem?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    LaunchedEffect(selectionModeRequested) { if (selectionModeRequested) { selectionMode = true; onSelectionModeHandled() } }
    val selection = remember { GallerySelectionModel() }
    val selectionSummary by selection.summary.collectAsStateWithLifecycle()
    var showFreeSpaceReview by remember { mutableStateOf(false) }
    var showAddToAlbum by remember { mutableStateOf(false) }
    var showCreateAlbum by remember { mutableStateOf(false) }
    var pendingFreeUpWorkflow by remember { mutableStateOf(false) }
    var freeUpScanStarted by remember { mutableStateOf(false) }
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
        GallerySnapshot(gallery, library, positions, gallery.groupBy { month(it.createdAt) }.toList(), galleryDevice.associateBy { it.uri })
        } finally { android.os.Trace.endSection() }
        }
    }
    val gallery = gallerySnapshot.items
    val libraryItems = gallerySnapshot.library
    val galleryPositions = gallerySnapshot.positions
    val gallerySections = gallerySnapshot.sections
    val localPhotoByUri = gallerySnapshot.photosByUri
    val cloudMediaCount = remember(libraryItems) { libraryItems.count { it.cloud != null } }
    val deviceMediaCount = remember(libraryItems) { libraryItems.count { it.deviceUri != null } }
    LaunchedEffect(gallery) {
        selection.updateMedia(gallery.map { it.selectable() }, localPhotoByUri) { month(it.createdAt) }
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(gridState, gallery, photosTab) {
        if (photosTab != 0) {
            vm.thumbnailWindow("photos", emptyList())
            return@LaunchedEffect
        }
        snapshotFlow {
            val visibleItemInfos = gridState.layoutInfo.visibleItemsInfo
            val positions = visibleItemInfos.mapNotNull { info ->
                val key = info.key as? String ?: return@mapNotNull null
                galleryPositions[key]
            }
            val visibleItems = visibleItemInfos.mapNotNull { info -> (info.key as? String)?.let { key -> gallery.getOrNull(galleryPositions[key] ?: -1) } }
            val localCandidates = visibleItems.filter { it.deviceUri != null && it.cloud == null }.mapNotNull { it.deviceUri?.let(localPhotoByUri::get) }
            val cloudCandidates = visibleItems.filter { it.deviceUri == null }.mapNotNull { it.cloud }
            if (positions.isEmpty()) Triple(emptyList<CloudFileEntity>(), emptySet(), emptyList<DevicePhoto>() to emptyList<CloudFileEntity>()) else {
                val first = (positions.min() - 6).coerceAtLeast(0)
                val last = (positions.max() + 6).coerceAtMost(gallery.size - 1)
                val thumbnailFiles = gallery.subList(first, last + 1).asSequence()
                    .filter { it.deviceUri == null }.mapNotNull { it.cloud }.distinctBy { it.key }.toList()
                val visible = gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet()
                Triple(thumbnailFiles, visible, localCandidates to cloudCandidates)
            }
        }.distinctUntilChanged().collect { (thumbnailFiles, visible, candidates) ->
            vm.thumbnailWindow("photos", thumbnailFiles, visible)
            if (source != "Cloud") vm.reconcileGalleryWindow(candidates.first, candidates.second, files, auth.accountId, destinationId)
        }
    }
    LaunchedEffect(freeUpWorkflowRequested) {
        if (freeUpWorkflowRequested) {
            pendingFreeUpWorkflow = true
            freeUpScanStarted = false
            photosTab = 0
            source = "All"
            onFreeUpWorkflowHandled()
        }
    }
    LaunchedEffect(pendingFreeUpWorkflow, galleryDevice, auth.step, destinationId) {
        if (!pendingFreeUpWorkflow) return@LaunchedEffect
        if (auth.step != AuthStep.READY || destinationId == 0L) {
            vm.message.value = "Connect Telegram and choose your private storage before freeing space."
            pendingFreeUpWorkflow = false
            return@LaunchedEffect
        }
        vm.cancelFreeUpScan()
        vm.highlightedMediaAction.value = VaultViewModel.MediaAction.FreeUpSpace
        vm.scanFreeUpSpace(galleryDevice)
        freeUpScanStarted = true
    }
    LaunchedEffect(pendingFreeUpWorkflow, freeSpace.scanning, freeSpace.eligible, freeUpScanStarted) {
        if (!pendingFreeUpWorkflow || !freeUpScanStarted || freeSpace.scanning) return@LaunchedEffect
        pendingFreeUpWorkflow = false
        val eligibleUris = freeSpace.eligible.map { it.photo.uri }
        if (eligibleUris.isEmpty()) {
            vm.message.value = "No local items can be freed safely. Cloud-only files and unverified backups were left unselected."
            vm.highlightedMediaAction.value = null
            return@LaunchedEffect
        }
        selectionMode = true
        selection.selectKeys(eligibleUris)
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
            Column(Modifier.fillMaxSize()) {
                if (selectionMode) {
                    GallerySelectionToolbar(selection) { exitSelection() }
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
                if (gallery.isEmpty()) {
                    EmptyState(Icons.Default.PhotoLibrary, "No photos to show",
                        if (!mediaAccess.any) "Allow photo library access to see your device photos." else "No photos or videos found.",
                        Modifier.weight(1f), action = {
                        if (auth.step != AuthStep.READY) OutlinedButton(onClick = onConnect) { Text("Connect Telegram") }
                    })
                } else {
                    Row(Modifier.weight(1f)) {
                        LazyVerticalGrid(state = gridState, modifier = Modifier.weight(1f), columns = GridCells.Adaptive(110.dp), contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = if (selectionMode) 160.dp else 96.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            gallerySections.forEach { (month, items) ->
                                item(span = { GridItemSpan(maxLineSpan) }, key = "month:$month") {
                                    val monthSelection by selection.groupState(month).collectAsStateWithLifecycle()
                                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(month, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                        if (selectionMode && monthSelection.totalCount > 0) TextButton(onClick = { scope.launch { selection.toggleGroup(month) } }) { Text(if (monthSelection.allSelected) "Deselect all" else "Select all${if (monthSelection.selectedCount > 0) " · ${monthSelection.selectedCount}/${monthSelection.totalCount}" else ""}") }
                                    }
                                }
                                items(items, key = { it.key }) { item ->
                                    DisposableEffect(item.key) { onDispose { selection.releaseItemState(item.key) } }
                                    val selectedFlow = remember(item.key) { selection.itemState(item.key) }
                                    val selected by selectedFlow.collectAsStateWithLifecycle()
                                    val thumbnailFlow = remember(item.cloud?.key) { item.cloud?.let { vm.thumbnailState(it.key) } }
                                    val thumbnail by (thumbnailFlow?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(VaultViewModel.ThumbnailUiState()) })
                                    Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainer).combinedClickable(
                                        onClick = {
                                            if (selectionMode) selection.toggle(item.key)
                                            else viewer = item
                                        },
                                        onLongClick = {
                                            selectionMode = true
                                            if (!selected) selection.toggle(item.key)
                                        }
                                    )) {
                                        val image = item.deviceUri ?: thumbnail.path
                                        val thumbnailError = thumbnail.error
                                        val painter = image?.let { rememberAsyncImagePainter(it) }
                                        val imageState = if (painter != null) painter.state.collectAsState().value else null
                                        if (painter != null) Image(painter, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                        else Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image, null, Modifier.align(Alignment.Center).size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (thumbnailError != null || imageState is AsyncImagePainter.State.Error) {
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
            onAddToAlbum = { vm.highlightedMediaAction.value = VaultViewModel.MediaAction.AddToAlbum; showAddToAlbum = true },
            onFreeUpSpace = {
                vm.highlightedMediaAction.value = VaultViewModel.MediaAction.FreeUpSpace
                scope.launch {
                    val photos = selection.selectedPhotos()
                    if (photos.isEmpty()) vm.message.value = "Free up space only removes verified local copies. Select backed-up device items."
                    else { vm.scanFreeUpSpace(photos); showFreeSpaceReview = true }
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
            onSelectAll = { scope.launch { if (selection.summary.value.allSelected) selection.deselectAll() else selection.selectAll() } },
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

    GalleryFreeSpaceReview(vm, showFreeSpaceReview) { showFreeSpaceReview = false }
    viewer?.let { selected ->
        val initial = gallery.indexOfFirst { it.key == selected.key }.coerceAtLeast(0)
        PhotoViewer(gallery, initial, vm, onDismiss = { viewer = null }, onDownload = { file -> viewer = null; onCloudFile(file) }, onBackup = { uri -> viewer = null; vm.upload(listOf(uri.toUri())) })
    }
}


@Composable
private fun GallerySelectionToolbar(selection: GallerySelectionModel, onCancel: () -> Unit) {
    val summary by selection.summary.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { scope.launch { if (summary.selectedCount > 0) selection.deselectAll() else selection.selectAll() } }) {
            Text(if (summary.selectedCount > 0) "Deselect all" else "Select all")
        }
        Text("${if (summary.selectedCount == 0) "None selected" else if (summary.allSelected) "All selected" else "Some selected"} · ${summary.selectedCount}/${summary.totalCount} · ${humanSize(summary.selectedBytes)}",
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onCancel) { Text("Cancel") }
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
private fun GalleryFreeSpaceReview(vm: VaultViewModel, visible: Boolean, onDismiss: () -> Unit) {
    if (!visible) return
    val state by vm.freeSpace.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        scope.launch { vm.finishFreeUpDeletion(result.resultCode == Activity.RESULT_OK) }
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
    val info = state.layoutInfo
    val total = info.totalItemsCount
    val shown = info.visibleItemsInfo.size.coerceAtLeast(1)
    val fraction = if (total <= shown) 0f else state.firstVisibleItemIndex.toFloat() / (total - shown).coerceAtLeast(1)
    val thumbFraction = if (total <= 0) 1f else (shown.toFloat() / total).coerceIn(.06f, 1f)
    val currentThumbFraction by rememberUpdatedState(thumbFraction)
    val thumbAlpha by animateFloatAsState(if (visible || dragging) 1f else .28f, label = "Gallery scrollbar fade")
    BoxWithConstraints(modifier = modifier
        .alpha(thumbAlpha)
        .pointerInput(total) {
            detectDragGestures(
                onDragStart = { dragging = true; visible = true },
                onDragEnd = { dragging = false },
                onDragCancel = { dragging = false },
                onDrag = { change, _ ->
                    change.consume()
                    val track = size.height.toFloat()
                    val thumb = track * currentThumbFraction
                    val next = ((change.position.y - thumb / 2) / (track - thumb).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    scope.launch { state.scrollToItem(((total - shown).coerceAtLeast(0) * next).toInt()) }
                }
            )
        }, contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxHeight().width(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .7f)))
        BoxWithConstraints(Modifier.fillMaxHeight().width(10.dp), contentAlignment = Alignment.TopCenter) {
            val trackHeight = maxHeight
            val thumbHeight = (trackHeight * thumbFraction).coerceAtLeast(28.dp).coerceAtMost(trackHeight)
            Box(Modifier.fillMaxWidth().height(thumbHeight).offset(y = (trackHeight - thumbHeight) * fraction)
                .clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = if (dragging) .95f else .72f)))
        }
    }
}

@Composable
internal fun PhotoViewer(items: List<GalleryItem>, initial: Int, vm: VaultViewModel, onDismiss: () -> Unit, onDownload: (CloudFileEntity) -> Unit, onBackup: (String) -> Unit) {
    if (items.isEmpty()) return
    val pager = rememberPagerState(initialPage = initial) { items.size }
    val viewing by vm.viewing.collectAsStateWithLifecycle()
    val selected = items[pager.currentPage.coerceAtMost(items.lastIndex)]
    LaunchedEffect(selected.key) {
        // Device photos are read directly. Cloud records go through the repository's size/SHA-256
        // validation even when a previously downloaded MediaStore copy is available.
        if (selected.deviceUri == null && selected.cloud != null) vm.openMedia(selected.cloud) else vm.closeMedia()
    }
    DisposableEffect(Unit) { onDispose { vm.closeMedia() } }
    var zoom by remember(pager.currentPage) { mutableFloatStateOf(1f) }
    var offsetX by remember(pager.currentPage) { mutableFloatStateOf(0f) }
    var offsetY by remember(pager.currentPage) { mutableFloatStateOf(0f) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF080E19), contentColor = Color.White) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close photo") }
                    Text(items[pager.currentPage].name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${pager.currentPage + 1}/${items.size}", Modifier.padding(12.dp))
                }
                HorizontalPager(pager, userScrollEnabled = zoom <= 1f, modifier = Modifier.weight(1f)) { index ->
                    val item = items[index]
                    val source = item.deviceUri
                        ?: viewing.takeIf { it.key == item.cloud?.key }?.path?.let(::File)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (source != null && item.isVideo && index == pager.currentPage) VideoPlayer(source.toString(), item.key)
                        else if (source != null && !item.isVideo) {
                            val painter = rememberAsyncImagePainter(source)
                            val painterState = painter.state.collectAsState().value
                            val imageModifier = Modifier.fillMaxSize().pointerInput(index, pager.currentPage) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2 || zoom > 1f) {
                                            zoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                            val pan = event.calculatePan()
                                            val xLimit = size.width * (zoom - 1) / 2
                                            val yLimit = size.height * (zoom - 1) / 2
                                            offsetX = (offsetX + pan.x).coerceIn(-xLimit, xLimit)
                                            offsetY = (offsetY + pan.y).coerceIn(-yLimit, yLimit)
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = offsetX; translationY = offsetY }
                            if (painterState is AsyncImagePainter.State.Error) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("This image preview could not be displayed.")
                                    Button(onClick = { item.cloud?.let(vm::openMedia) ?: vm.loadDevicePhotos() }) { Text("Retry") }
                                }
                            } else Image(painter, item.name, imageModifier, contentScale = ContentScale.Fit)
                        }
                        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.CloudDownload, null, Modifier.size(60.dp))
                            val error = viewing.takeIf { it.key == item.cloud?.key }?.error
                            if (error != null) {
                                Text(error, Modifier.padding(horizontal = 24.dp))
                                item.cloud?.let { file -> Button(onClick = { vm.openMedia(file) }) { Text("Retry") } }
                            } else {
                                CircularProgressIndicator()
                                Text(mediaViewProgressText(item.isVideo, viewing.copy(total = item.cloud?.size ?: viewing.total)))
                                TextButton(onClick = vm::cancelMedia) { Text("Cancel download") }
                            }
                        }
                    }
                }
                val current = items[pager.currentPage]
                Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column { Text(current.status); Text(date(current.createdAt), style = MaterialTheme.typography.bodySmall) }
                    if (current.deviceUri != null) {
                        if (current.cloud == null) FilledTonalButton(onClick = { onBackup(current.deviceUri) }) { Text("Back up") }
                    } else current.cloud?.let { file ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { vm.download(file) }) {
                                Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Download")
                            }
                            TextButton(onClick = { onDownload(file) }) { Text("Details") }
                        }
                    }
                }
            }
        }
    }
}

/** Full verified download before playback; Android's player supplies play/pause, seek and duration. */
@Composable
private fun VideoPlayer(source: String, key: String) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var position by rememberSaveable(key) { mutableIntStateOf(0) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var prepared by remember(source) { mutableStateOf(false) }
    // Resolve the video source to a URI the system media player process can read.
    // The system-process mediaserver cannot access private app file paths via file://.
    // Use FileProvider for private files (cacheDir / filesDir) so Android grants
    // the mediaserver process a temporary read permission via a content URI.
    val resolvedUri = remember(source) {
        runCatching {
            when {
                source.startsWith("content://") -> source.toUri()
                source.startsWith("file://") -> FileProvider.getUriForFile(
                    context, "${context.packageName}.files", File(Uri.parse(source).path ?: source)
                )
                else -> FileProvider.getUriForFile(context, "${context.packageName}.files", File(source))
            }
        }.getOrNull()
    }
    val player = remember(resolvedUri) { resolvedUri?.let { uri -> VideoView(context).apply {
        setMediaController(MediaController(context).also { it.setAnchorView(this) })
        setVideoURI(uri)
        setOnPreparedListener { prepared = true; seekTo(position); start() }
        setOnErrorListener { _, _, _ -> error = "This video could not be played on this device. Save a copy to open it with another player."; true }
    } } }
    if (player == null) {
        Text("This video is unavailable to the media player. Download it again or open a saved copy.")
    } else {
        DisposableEffect(player, lifecycle) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) { position = player.currentPosition; player.pause() } }
            lifecycle.addObserver(observer)
            onDispose { position = player.currentPosition; player.stopPlayback(); lifecycle.removeObserver(observer) }
        }
        VideoPlayerSurface(player, prepared, error)
    }
}

@Composable
internal fun VideoPlayerSurface(player: VideoView, prepared: Boolean, error: String?) {
    Box(Modifier.fillMaxSize()) {
        // Keep VideoView attached while preparing: its SurfaceView must exist before
        // MediaPlayer can report OnPrepared. Gating AndroidView on `prepared` deadlocks.
        AndroidView(factory = { player }, modifier = Modifier.fillMaxSize().testTag("shared-video-player"))
        if (error != null || !prepared) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                if (error != null) Text(error, Modifier.padding(24.dp))
                else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("Preparing local video playback...")
                }
            }
        }
    }
}

@Composable
internal fun DriveScreen(files: List<CloudFileEntity>, folders: List<ManagedFolderEntity>, destination: Destination?, auth: AuthState, vm: VaultViewModel, onConnect: () -> Unit, onFile: (CloudFileEntity) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var grid by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf("Newest") }
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    var createDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ManagedFolderEntity?>(null) }
    var moveTarget by remember { mutableStateOf<CloudFileEntity?>(null) }
    var folderName by remember { mutableStateOf("") }
    val current = folders.firstOrNull { it.id == folderId }
    LaunchedEffect(folders, folderId) { if (folderId != null && current == null) folderId = null }
    val currentPath = remember(folders, folderId) { folderId?.let { managedPath(folders, it) }.orEmpty() }
    val children = remember(folders, folderId) { folders.filter { it.parentId == folderId }.sortedBy { it.name.lowercase() } }
    val visible = remember(files, query, sort, folderId, currentPath) {
        files.filter { it.name.contains(query, ignoreCase = true) &&
            (if (it.folderId != null) it.folderId == folderId else it.folder == currentPath) }
            .let { list -> when (sort) { "Name" -> list.sortedBy { it.name.lowercase() }; "Size" -> list.sortedByDescending { it.size }; else -> list.sortedByDescending { it.uploadedAt } } }
    }
    val totalBytes = remember(files) { files.sumOf { it.size } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), singleLine = true,
                placeholder = { Text("Search files...") }, leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(14.dp))
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (folderId == null) "My Drive" else current?.name ?: "My Drive", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text("${files.size} files across all folders · ${humanSize(totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (folderId != null) IconButton(onClick = { folderId = current?.parentId }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to parent folder") }
                TextButton(onClick = { folderName = ""; createDialog = true }, enabled = destination != null && auth.step == AuthStep.READY) {
                    Icon(Icons.Default.CreateNewFolder, null); Text("New folder")
                }
            }
        }
        if (folderId != null) item { Text(currentPath, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Newest", "Name", "Size").forEach { value -> FilterChip(sort == value, onClick = { sort = value }, label = { Text(value) }) }
                IconButton(onClick = { grid = !grid }) { Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, "Toggle file layout") }
            }
        }
        items(children, key = { "folder:${it.id}" }) { child ->
            ListItem(modifier = Modifier.clickable { folderId = child.id }, headlineContent = { Text(child.name) },
                supportingContent = { Text("Folder") }, leadingContent = { Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { IconButton(onClick = { renameTarget = child; folderName = child.name }) { Icon(Icons.Default.Edit, "Rename ${child.name}") } })
        }
        if (visible.isEmpty() && children.isEmpty()) item {
            EmptyState(Icons.Default.FolderOpen,
                if (query.isNotBlank()) "No matching files" else if (folderId == null) "A home for every file" else "This folder is empty",
                if (query.isNotBlank()) "Try another filename." else if (folderId == null) "Upload files or create a folder in your private storage." else "Move files here, or create a folder inside this one.", action = {
                    if (auth.step != AuthStep.READY || destination == null) OutlinedButton(onClick = onConnect) { Text("Set up storage") }
                })
        } else if (grid) {
            items(visible.chunked(2), key = { row -> row.joinToString { it.key } }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { file ->
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.weight(1f).clickable(onClick = { onFile(file) })) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(fileIcon(file.mimeType), null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                Text(humanSize(file.size), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { moveTarget = file }) { Text("Move") }
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else {
            items(visible, key = { it.key }) { file ->
                ListItem(modifier = Modifier.clickable(onClick = { onFile(file) }),
                    headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${humanSize(file.size)} · ${date(file.uploadedAt)}") },
                    leadingContent = { Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp)) { Icon(fileIcon(file.mimeType), null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary) } },
                    trailingContent = { Row { IconButton(onClick = { moveTarget = file }) { Icon(Icons.AutoMirrored.Filled.DriveFileMove, "Move ${file.name}") }; IconButton(onClick = { onFile(file) }) { Icon(Icons.Default.MoreVert, "File details and actions") } } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface))
                HorizontalDivider(Modifier.padding(start = 76.dp, end = 20.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            }
        }
    }
    if (createDialog) AlertDialog(onDismissRequest = { createDialog = false }, title = { Text("Create folder") },
        text = { OutlinedTextField(folderName, { folderName = it }, label = { Text("Folder name") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { createDialog = false; vm.createFolder(folderId, folderName) }, enabled = folderName.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = { createDialog = false }) { Text("Cancel") } })
    renameTarget?.let { target -> AlertDialog(onDismissRequest = { renameTarget = null }, title = { Text("Rename folder") },
        text = { OutlinedTextField(folderName, { folderName = it }, label = { Text("Folder name") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { renameTarget = null; vm.renameFolder(target.id, folderName) }, enabled = folderName.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }) }
    moveTarget?.let { file -> AlertDialog(onDismissRequest = { moveTarget = null }, title = { Text("Move ${file.name}") },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            TextButton(onClick = { moveTarget = null; vm.moveFile(file, null) }) { Text("My Drive") }
            folders.sortedBy { managedPath(folders, it.id) }.forEach { target ->
                TextButton(onClick = { moveTarget = null; vm.moveFile(file, target.id) }) { Text(managedPath(folders, target.id)) }
            }
        } }, confirmButton = { TextButton(onClick = { moveTarget = null }) { Text("Cancel") } }) }
}
private fun managedPath(folders: List<ManagedFolderEntity>, id: String): String {
    val byId = folders.associateBy { it.id }
    val parts = mutableListOf<String>()
    var node = byId[id]
    var remaining = 32
    while (node != null && remaining-- > 0) { parts.add(node.name); node = node.parentId?.let(byId::get) }
    return parts.asReversed().joinToString("/")
}
@Composable
private fun BackupScreen(transfers: List<TransferEntity>, vm: VaultViewModel, auth: AuthState, destination: Destination?, busy: Boolean) {
    var failuresOnly by rememberSaveable { mutableStateOf(false) }
    val backup by vm.backupPrefs.collectAsStateWithLifecycle()
    val automaticBackupIsCurrent = backup.enabled && backup.account == auth.accountId && backup.chat == destination?.id
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { BackupStatus(vm, transfers, busy) }
        if (automaticBackupIsCurrent) item {
            TextButton(onClick = vm::backupNow, enabled = !busy && !backup.paused, modifier = Modifier.padding(horizontal = 16.dp)) {
                Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Check for new media")
            }
        }
        item { Text("Transfers", Modifier.padding(start = 20.dp, top = 16.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        item { FilterChip(failuresOnly, { failuresOnly = !failuresOnly }, modifier = Modifier.padding(horizontal = 20.dp), label = { Text(if (failuresOnly) "Showing items needing attention" else "Show items needing attention") }) }
        if (transfers.isEmpty()) item { Text("No transfers yet", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(transfers.filter { !failuresOnly || it.state == "FAILED" }, key = { it.id }) { transfer ->
                val state = TransferState.valueOf(transfer.state)
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (transfer.direction == "UPLOAD") Icons.Default.Upload else Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp)); Text(transfer.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            if (state == TransferState.COMPLETED) Icon(Icons.Default.CheckCircle, "Verified completion", tint = MaterialTheme.colorScheme.tertiary)
                        }
                        val fraction = if (transfer.totalBytes > 0) (transfer.transferredBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f) else 0f
                        Text("${transfer.direction.lowercase().replaceFirstChar { it.uppercase() }} Â· ${state.name.lowercase().replaceFirstChar { it.uppercase() }} Â· ${humanSize(transfer.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                        if (state !in TransferRules.terminal) {
                            if (state in setOf(TransferState.PREPARING, TransferState.VERIFYING)) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            Text(if (state == TransferState.QUEUED) "Waiting for network, constraints, or another transfer" else "${(fraction * 100).toInt()}% transferred", style = MaterialTheme.typography.labelSmall)
                        }
                        transfer.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (state == TransferState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state in setOf(TransferState.FAILED, TransferState.CANCELLED)) TextButton(onClick = { vm.retry(transfer.id) }) { Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Retry / reconcile") }
                            if (state !in TransferRules.terminal) TextButton(onClick = { vm.cancel(transfer.id) }) { Text("Cancel") }
                        }
                    }
                }
        }
    }
}

@Composable
private fun SettingsScreen(vm: VaultViewModel, prefs: Preferences, auth: AuthState, destination: Destination?, busy: Boolean) {
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val cache by vm.cacheBytes.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    var create by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var channelId by rememberSaveable(stateSaver = NonNullStringStateSaver) { mutableStateOf("") }
    BackHandler(enabled = section != null) { section = null }
    val sections = listOf(
        Triple("Account", Icons.Default.AccountCircle, "Telegram connection and sign-in"),
        Triple("Private Storage", Icons.Default.Cloud, "Your selected storage destination"),
        Triple("Network", Icons.Default.Wifi, "Transfer network preferences"),
        Triple("Appearance", Icons.Default.Palette, "Theme and display"),
        Triple("Storage", Icons.Default.Storage, "Local cache and space"),
        Triple("About", Icons.Default.Info, "Version, privacy, and licenses"),
    )
    LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
        if (section == null) {
            item { Text("Settings", Modifier.padding(start = 20.dp, top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold) }
            items(sections, key = { it.first }) { (title, icon, subtitle) ->
                ListItem(modifier = Modifier.clickable { section = title }, headlineContent = { Text(title) },
                    supportingContent = { Text(subtitle) }, leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { section = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Settings") }
                    Text(section.orEmpty(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
            }
            when (section) {
                "Free up space" -> item { FreeUpSpaceScreen(vm, auth, destination) }
                "Account" -> {
                    item {
                        Surface(Modifier.padding(horizontal = 20.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Default.AccountCircle, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(if (auth.step == AuthStep.READY) "Telegram connected" else "Connect your Telegram", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                }
                                Text(auth.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (auth.accountId != 0L) Text("Account ID ${auth.accountId}", style = MaterialTheme.typography.bodySmall)
                                if (auth.step in setOf(AuthStep.PHONE, AuthStep.CODE, AuthStep.PASSWORD, AuthStep.EMAIL, AuthStep.EMAIL_CODE)) AuthenticationInput(auth, busy, vm::authenticate)
                                if (auth.step == AuthStep.CLOSED) Button(onClick = vm::connect, enabled = !busy) { Text("Connect Telegram") }
                                if (auth.step == AuthStep.READY) TextButton(onClick = { logout = true }, enabled = !busy) { Text("Sign out") }
                                else if (auth.step !in setOf(AuthStep.SETUP_REQUIRED, AuthStep.CLOSED, AuthStep.STARTING, AuthStep.CLOSING)) TextButton(onClick = vm::cancelLogin, enabled = !busy) { Text("Cancel connection") }
                            }
                        }
                    }
                }
                "Private Storage" -> {
                    item {
                        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(destination?.let { "${it.title} · ${it.id}" } ?: "No storage channel selected", fontWeight = FontWeight.SemiBold)
                            Text("Private channel used for your cloud files.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (auth.step == AuthStep.READY && auth.accountId != 0L) {
                                OutlinedButton(onClick = vm::discover, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Find existing TeleVault storage") }
                                candidates.forEach { candidate -> OutlinedButton(onClick = { vm.select(candidate.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Use ${candidate.title} · ${candidate.id}") } }
                                OutlinedTextField(channelId, { channelId = it }, label = { Text("Existing private channel ID (optional)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                                if (channelId.toLongOrNull() != null) TextButton(onClick = { channelId.toLongOrNull()?.let(vm::select) }, enabled = !busy) { Text("Verify and use this destination") }
                                if (destination == null) Button(onClick = { create = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Create private storage…") }
                                else OutlinedButton(onClick = vm::rebuild, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Rebuild cloud index") }
                            }
                        }
                    }
                }
                "Network" -> {
                    item { SettingToggle("Wi-Fi only", "Use Wi-Fi for uploads and downloads.", prefs.wifiOnly, vm::wifi, busy) }
                    item { SettingToggle("Only while charging", "Wait to transfer until the phone is charging.", prefs.chargingOnly, vm::charging, busy) }
                }
                "Appearance" -> item {
                    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Theme", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (value, label) ->
                                FilterChip(prefs.theme == value, { vm.theme(value) }, label = { Text(label) }, enabled = !busy)
                            }
                        }
                    }
                }
                "Storage" -> {
                    item { SettingsLink("Free up space", Icons.Default.CleaningServices) { section = "Free up space" } }
                    item { ListItem(headlineContent = { Text("Temporary media cache") }, supportingContent = { Text("${humanSize(cache)} used · Cached previews and verified media") }, trailingContent = { TextButton(onClick = vm::clearCache, enabled = !busy) { Text("Clear cache") } }) }
                    item { Text("Cache limit", Modifier.padding(start = 20.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall) }
                    item { Row(Modifier.padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(256, 512, 1024, 2048).forEach { mb -> FilterChip(prefs.cacheMb == mb, onClick = { vm.cacheLimit(mb) }, label = { Text(if (mb < 1024) "$mb MB" else "${mb / 1024} GB") }, enabled = !busy) }
                    } }
                    item { Text("This is local device cache usage. It does not measure your Telegram cloud library.", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                "About" -> {
                    item { ListItem(headlineContent = { Text("TeleVault ${BuildConfig.VERSION_NAME}") }, supportingContent = { Text("Private file storage using your Telegram account") }, leadingContent = { Icon(Icons.Default.CloudQueue, null) }) }
                    item { SettingsLink("Privacy & storage limits", Icons.Default.PrivacyTip) { info = "TeleVault is an independent third-party app, not affiliated with Telegram. Selected files are uploaded directly through your own Telegram account to your approved private channel. Authentication stays in app-private TDLib storage; TeleVault has no separate server, ads, or analytics. Telegram cloud storage is not end-to-end encrypted. Telegram's terms, quotas, API restrictions, and account limits apply. This version uses a conservative 2 GB file limit. Keep an independent backup of important files. Permissions are requested only for browsing your device library; the photo picker needs no broad library access. Uninstalling removes local preferences and session data; recover files by choosing your original channel and rebuilding its index." } }
                    item { SettingsLink("Open-source acknowledgements", Icons.Default.Code) { info = "TDLib — Boost Software License 1.0 (Telegram). Kotlin, AndroidX, Jetpack Compose, Material 3, Room, DataStore, WorkManager, Hilt — Apache License 2.0. Coil — Apache License 2.0. Official TDLib source and license are recorded in docs/tdlib." } }
                }
            }
        }
    }
    if (create) AlertDialog(onDismissRequest = { create = false }, title = { Text("Create your private storage?") },
        text = { Text("TeleVault will create one private Telegram channel named TeleVault in your account. Only you will be a member. It will check for existing storage first. Do not make this channel public or add other members.") },
        confirmButton = { TextButton(onClick = { create = false; vm.createDestination() }) { Text("Create channel") } }, dismissButton = { TextButton(onClick = { create = false }) { Text("Cancel") } })
    if (logout) AlertDialog(onDismissRequest = { logout = false }, title = { Text("Sign out of Telegram?") }, text = { Text("Active transfers will stop. Cloud files stay in your private channel. Reconnect the same account to access them again.") },
        confirmButton = { TextButton(onClick = { logout = false; vm.logout() }) { Text("Sign out") } }, dismissButton = { TextButton(onClick = { logout = false }) { Text("Stay connected") } })
    info?.let { text -> AlertDialog(onDismissRequest = { info = null }, title = { Text("About TeleVault") }, text = { Text(text, Modifier.verticalScroll(rememberScrollState())) }, confirmButton = { TextButton(onClick = { info = null }) { Text("Done") } }) }
}

@Composable
private fun FreeUpSpaceScreen(vm: VaultViewModel, auth: AuthState, destination: Destination?) {
    val context = LocalContext.current
    val state by vm.freeSpace.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    val deleteConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        scope.launch { vm.finishFreeUpDeletion(result.resultCode == Activity.RESULT_OK) }
    }
    DisposableEffect(Unit) { onDispose { vm.cancelFreeUpScan() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Free up space", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Choose device originals in Photos and tap Free up space. Only selected items are verified; items without sufficient upload and live-message evidence stay on this device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (Build.VERSION.SDK_INT < 30) Text("Removal is unavailable on this Android version. Your local files will be kept.", color = MaterialTheme.colorScheme.error)
        if (state.scanning) {
            LinearProgressIndicator(progress = { if (state.total > 0) state.scanned.toFloat() / state.total else 0f }, Modifier.fillMaxWidth())
            Text("Checking ${state.scanned} of ${state.total} photos and videos…")
            TextButton(onClick = vm::cancelFreeUpScan) { Text("Cancel scan") }
        } else if (state.total == 0 && state.result == null) {
            Text("Select device originals on the Photos page to verify only those items.")
        } else {
            Text("${state.eligible.size} verified eligible · estimated ${humanSize(state.eligible.sumOf { it.photo.size })}",
                style = MaterialTheme.typography.titleSmall)
            Text("${state.skipped} skipped after verification checks:", style = MaterialTheme.typography.bodySmall)
            state.skipReasons.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                Text("$count · ${reason.userLabel}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Only selected local originals are removed. Their Telegram copies are retained. Cloud-only media may need downloading again and local originals may no longer be available to other gallery apps offline. Estimated bytes may differ from actual storage recovered.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.eligible.take(100).forEach { item ->
                val checked = item.photo.uri in state.selectedUris
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = { vm.toggleFreeUpSelection(item.photo.uri) })
                    Column(Modifier.weight(1f)) {
                        Text(item.photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${humanSize(item.photo.size)} · verified cloud copy", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (state.eligible.size > 100) Text("Deletion consent is requested in batches of up to 100 items.", style = MaterialTheme.typography.bodySmall)
            if (state.eligible.isNotEmpty()) {
                Button(onClick = { confirm = true }, enabled = state.selectedUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30,
                    modifier = Modifier.fillMaxWidth()) { Text("Review ${state.selectedUris.size} selected") }
            } else Text("Nothing is currently safe to remove. Files without fresh cloud proof will stay on this device.")
            state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove selected local originals?") },
        text = { Text("TeleVault will recheck each selected file before asking Android to permanently delete it. Only local originals are selected; Telegram cloud copies remain. Android will show its own confirmation. If you cancel, no deletion is counted.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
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
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@RequiresApi(30)
internal fun createMediaDeleteRequest(context: android.content.Context, uris: List<String>): android.app.PendingIntent {
    return MediaStore.createDeleteRequest(context.contentResolver, uris.map(Uri::parse))
}

@Composable
private fun BackupControls(
    vm: VaultViewModel,
    auth: AuthState,
    destination: Destination?,
    busy: Boolean,
    backup: BackupPreferences,
    enabled: Boolean,
    pending: Int,
    uploading: Int,
) {
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    var setup by rememberSaveable { mutableStateOf(false) }
    var videos by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val action = BackupPresentation.controlAction(enabled, backup.paused, pending, uploading)
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val notificationsAllowed = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.loadDevicePhotos(); vm.previewBackup(videos, emptySet())
    }
    if (enabled) {
        ListItem(headlineContent = { Text("Automatic backup") }, supportingContent = { Text(if (backup.paused) "Paused" else "On") },
            trailingContent = { Switch(checked = true, onCheckedChange = { vm.disableBackup() }, enabled = !busy) })
        BackupPauseResumeControl(action, enabled = !busy) { selected ->
            vm.pauseBackup(BackupPresentation.pausedAfter(selected))
        }
    } else {
        ListItem(headlineContent = { Text("Automatic backup") }, supportingContent = { Text("Off") },
            trailingContent = { Switch(checked = false, onCheckedChange = { setup = true }, enabled = !busy && auth.step == AuthStep.READY && destination != null && index != null) })
        if (index == null) Text("Choose storage and finish cloud recovery before setup.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed) {
        Text("Transfer notifications are off.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable notifications") }
    }
    if (setup) AlertDialog(onDismissRequest = { setup = false }, title = { Text("Choose what to back up") }, text = {
        Column {
            Text("Choose whether to include videos. You can review folders and the item count before backup starts.")
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(videos, { videos = it }); Text("Include videos") }
        }
    }, confirmButton = { TextButton(onClick = {
        setup = false
        permissions.launch(buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                if (videos) add(Manifest.permission.READ_MEDIA_VIDEO)
                if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }.toTypedArray())
    }) { Text("Review library") } }, dismissButton = { TextButton(onClick = { setup = false }) { Text("Cancel") } })
    val preview by vm.backupPreview.collectAsStateWithLifecycle()
    preview?.let { p -> AlertDialog(onDismissRequest = { vm.backupPreview.value = null }, title = { Text("Confirm initial backup") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${p.count} accessible ${if (p.videos) "photos and videos" else "photos"} will be checked. Verified cloud copies are kept; new eligible media can be backed up automatically.")
            if (p.limited) Text("Access is limited. These counts do not cover your entire library.", color = MaterialTheme.colorScheme.error)
            Text("Folders (no selection means all):", fontWeight = FontWeight.SemiBold)
            p.albums.forEach { (album, count) -> Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(album in p.selectedAlbums, onCheckedChange = { vm.previewBackup(p.videos, toggle(p.selectedAlbums, album)) }, enabled = !busy)
                Text("$album · $count")
            } }
            Text("Uploads follow Wi-Fi and charging preferences. Android may schedule large libraries across several batches.")
        }
    }, confirmButton = { TextButton(onClick = vm::enableBackup, enabled = !busy) { Text("Enable automatic backup") } },
        dismissButton = { TextButton(onClick = { vm.backupPreview.value = null }) { Text("Cancel") } }) }
}
@Composable
internal fun BackupStatusSurface(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("backup_status_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun BackupPauseResumeControl(
    action: BackupControlAction?,
    enabled: Boolean = true,
    onAction: (BackupControlAction) -> Unit,
) {
    if (action == null) return
    OutlinedButton(onClick = { onAction(action) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Icon(if (action == BackupControlAction.RESUME) Icons.Default.PlayArrow else Icons.Default.Pause, null)
        Spacer(Modifier.width(8.dp))
        Text(if (action == BackupControlAction.RESUME) "Resume backup" else "Pause backup")
    }
}

@Composable
private fun BackupStatus(vm: VaultViewModel, transfers: List<TransferEntity>, busy: Boolean) {
    val counts by vm.backupCounts.collectAsStateWithLifecycle()
    val ambiguousTransfers by vm.ambiguousBackupTransfers.collectAsStateWithLifecycle()
    val speed by vm.backupThroughput.collectAsStateWithLifecycle()
    val activity by vm.backupActivity.collectAsStateWithLifecycle()
    val backup by vm.backupPrefs.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val access by vm.mediaAccess.collectAsStateWithLifecycle()
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    val cooldown by vm.backupCooldown.collectAsStateWithLifecycle()
    val cooldownRaw = cooldown.raw.takeIf { cooldown.accountId == auth.accountId && auth.accountId != 0L }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var confirmAbsentTransfer by remember { mutableStateOf<TransferEntity?>(null) }
    var remainingMillis by remember(cooldown.accountId, cooldownRaw) { mutableStateOf(vm.cooldownRemainingMillis(cooldownRaw)) }
    val enabled = backup.enabled && backup.account == auth.accountId && backup.chat == destination?.id
    val discovered = counts.eligible
    val completed = counts.completed.coerceAtMost(discovered)
    val progress = if (discovered > 0) completed.toFloat() / discovered else 0f
    val waitConditions = buildList {
        if (prefs?.wifiOnly != false) add("Wi-Fi")
        if (prefs?.chargingOnly == true) add("charging")
    }.joinToString(" and ")
    val rateLimitedTransfer = transfers.firstOrNull { it.state == "FAILED" && it.error?.contains("wait", ignoreCase = true) == true }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshBackupCooldown(auth.accountId) }
    LaunchedEffect(cooldown.accountId, cooldownRaw, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (cooldownRaw != null && cooldownRaw != "unknown") {
                val remaining = vm.cooldownRemainingMillis(cooldownRaw)
                remainingMillis = remaining
                if (!BackupCooldown.isActive(cooldownRaw, remaining)) {
                    vm.refreshBackupCooldown(cooldown.accountId)
                    break
                }
                kotlinx.coroutines.delay(1_000)
            }
        }
    }
    val cooldownVisible = BackupPresentation.cooldownVisible(cooldown.accountId, auth.accountId, cooldownRaw, remainingMillis)
    val status = when {
        !enabled -> "Automatic backup is off"
        backup.paused -> "Backup is paused"
        cooldownVisible -> "Telegram requested a cooldown"
        counts.failed > 0 -> "Some items need attention"
        activity.contains("Discovering", ignoreCase = true) -> "Checking your library"
        counts.uploading > 0 -> "Backing up your photos"
        counts.pending > 0 -> if (waitConditions.isNotBlank()) "Waiting for $waitConditions or Android scheduling" else "Waiting for network or Android scheduling"
        discovered > 0 && completed >= discovered -> "Backup complete"
        activity.contains("Scan finished", ignoreCase = true) && discovered == 0 -> "No items need backup"
        activity.contains("Scan finished", ignoreCase = true) -> "Backup is up to date"
        activity.contains("No automatic backup scan yet", ignoreCase = true) -> "Ready when you are"
        else -> activity
    }
    val activeTransfer = BackupPresentation.currentUpload(transfers)
    val currentFile = activeTransfer?.let(BackupPresentation::currentFileLabel)
        ?: activity.takeIf { it.startsWith("Backing up ") }
    val currentFileProgress = activeTransfer?.let(BackupPresentation::currentFileProgress)
    BackupStatusSurface {
        Text(status, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
        if (cooldownVisible) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.HourglassTop, null, tint = MaterialTheme.colorScheme.primary)
                Text("Telegram cooldown", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(BackupCooldown.formatCountdown(remainingMillis ?: 0L), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Text(BackupCooldown.cardStatus(cooldownRaw, remainingMillis, backup.paused && enabled, rateLimitedTransfer?.direction?.lowercase())
                ?: "Telegram temporarily limited uploads.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(BackupCooldown.automaticResumeText(cooldownRaw, remainingMillis, enabled, backup.paused && enabled),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (enabled) Text("Backed up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (enabled) Text("$completed / $discovered items", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (enabled && discovered > 0 && !activity.contains("Discovering", ignoreCase = true)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f))
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
        } else if (enabled && counts.uploading > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(modifier = Modifier.weight(1f))
            }
        }
        if (activeTransfer != null) {
            if (currentFileProgress != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Current file", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LinearProgressIndicator(progress = { currentFileProgress }, modifier = Modifier.weight(1f))
                    Text("${(currentFileProgress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (enabled && counts.uploading > 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Transfer rate: ${speed.filesPerMinute} files/min", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BackupPresentation.etaLabel(counts.pending + counts.uploading, speed.filesPerMinute)?.let { eta ->
                    Text("ETA: $eta", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(currentFile ?: if (counts.pending > 0) "Waiting for network, constraints, or Android scheduling" else "No file is uploading",
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        if (enabled) Text(destination?.title.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (enabled && !access.full(backup.videos)) Text("Counts cover only media Android lets TeleVault access.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (index == null) Text("Choose storage and finish recovery before enabling backup.", style = MaterialTheme.typography.bodySmall)
        Text(counts.lastSuccess?.let { "Last backed up ${date(it)}" } ?: "No successful backup yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rateLimitedTransfer != null && !cooldownVisible) Text("${rateLimitedTransfer.error} Review the affected transfer before retrying.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (counts.failed > 0 && enabled && !backup.paused) TextButton(onClick = vm::retryBackups) { Text("Reconcile failed items") }
        if (enabled && !backup.paused) ambiguousTransfers.forEach { transfer ->
            Text("Unconfirmed upload: ${transfer.name}. Telegram may already have accepted it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { confirmAbsentTransfer = transfer }, enabled = !busy) {
                Text("Retry after checking Telegram")
            }
        }
        HorizontalDivider()
        BackupControls(vm, auth, destination, busy, backup, enabled, counts.pending, counts.uploading)
    }
    confirmAbsentTransfer?.let { transfer ->
        AlertDialog(
            onDismissRequest = { confirmAbsentTransfer = null },
            title = { Text("Confirm the upload is absent") },
            text = { Text("Check the approved Telegram storage channel for ${transfer.name}. The earlier upload may have succeeded. Continue only if you confirmed that this file is not in the channel; retrying while it exists can create a duplicate.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirmAbsentTransfer = null
                    transfer.pendingMessageId?.let { vm.retryAmbiguousBackupAfterConfirmedAbsence(transfer.id, it) }
                }) { Text("I checked; retry upload") }
            },
            dismissButton = { TextButton(onClick = { confirmAbsentTransfer = null }) { Text("Cancel") } },
        )
    }
}
@Composable
private fun AuthenticationInput(auth: AuthState, busy: Boolean, submit: (String) -> Unit) {
    // Never save passwords or codes into SavedStateHandle, rememberSaveable, or preferences.
    var value by remember(auth.step) { mutableStateOf("") }
    val password = auth.step == AuthStep.PASSWORD
    val label = when (auth.step) { AuthStep.PHONE -> "Phone number with country code"; AuthStep.PASSWORD -> "Two-step verification password"; AuthStep.EMAIL -> "Email address"; else -> "Verification code" }
    OutlinedTextField(value, { value = it }, singleLine = true, enabled = !busy, label = { Text(label) },
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when (auth.step) { AuthStep.PHONE -> KeyboardType.Phone; AuthStep.PASSWORD -> KeyboardType.Password; AuthStep.EMAIL -> KeyboardType.Email; else -> KeyboardType.Text }), modifier = Modifier.fillMaxWidth())
    Button(onClick = { val submitted = value; value = ""; submit(submitted) }, enabled = !busy && value.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Continue securely") }
}

@Composable private fun SectionLabel(title: String) { Text(title, Modifier.padding(start = 20.dp, top = 24.dp, bottom = 10.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
@Composable private fun SettingToggle(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit, busy: Boolean) { ListItem(headlineContent = { Text(title) }, supportingContent = { Text(description) }, trailingContent = { Switch(checked, change, enabled = !busy) }) }
@Composable private fun SettingsLink(title: String, icon: ImageVector, action: () -> Unit) { ListItem(modifier = Modifier.clickable(onClick = action), headlineContent = { Text(title) }, leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }) }
private fun toggle(values: Set<String>, key: String) = if (key in values) values - key else values + key
private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
private fun month(value: Long) = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(value))
private fun fileIcon(mime: String): ImageVector = when { mime.startsWith("image/") -> Icons.Default.Image; mime.startsWith("video/") -> Icons.Default.Videocam; mime.startsWith("audio/") -> Icons.Default.AudioFile; mime == "application/pdf" -> Icons.Default.PictureAsPdf; mime.contains("zip") -> Icons.Default.FolderZip; else -> Icons.AutoMirrored.Filled.InsertDriveFile }
