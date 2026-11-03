package com.allen.televault.core.navigation

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.navigation.compose.*
import com.allen.televault.BuildConfig
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.Preferences
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.feature.files.DriveScreen
import com.allen.televault.feature.files.DriveMediaViewerLayer
import com.allen.televault.feature.files.onDriveFileSelected
import com.allen.televault.feature.photos.PhotosScreen
import com.allen.televault.feature.backup.BackupScreen
import com.allen.televault.feature.settings.SettingsScreen
import com.allen.televault.feature.account.AccountProfileButton
import com.allen.televault.feature.account.AccountPanelOverlay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private data class DrawerTab(val route: String, val label: String, val icon: ImageVector)
private val drawerTabs = listOf(
    DrawerTab("photos", "Photos", Icons.Default.PhotoLibrary),
    DrawerTab("files", "Files", Icons.Default.Folder),
    DrawerTab("backup", "Backup", Icons.Default.Backup),
    DrawerTab("settings", "Settings", Icons.Default.Settings),
)

private data class BackgroundActivityStatus(
    val title: String,
    val detail: String? = null,
    val progress: Float? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeleVaultApp(vm: VaultViewModel, prefs: Preferences) {
    var openAccountSetupAfterOnboarding by rememberSaveable { mutableStateOf(false) }
    var openAccountPage by rememberSaveable { mutableStateOf(false) }
    if (!prefs.onboarded) {
        Onboarding {
            openAccountSetupAfterOnboarding = true
            vm.completeOnboarding()
        }
        return
    }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "photos"
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val indexedFiles by vm.files.collectAsStateWithLifecycle()
    val managedFolders by vm.folders.collectAsStateWithLifecycle()
    val files = remember(indexedFiles, auth.accountId, destination?.id) { indexedFiles.filter { it.accountId == auth.accountId && it.chatId == destination?.id } }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val freeSpace by vm.freeSpace.collectAsStateWithLifecycle()
    val mediaRefreshing by vm.mediaIndexRefreshing.collectAsStateWithLifecycle()
    val viewing by vm.viewing.collectAsStateWithLifecycle()
    val transferRows by vm.transfers.collectAsStateWithLifecycle()
    val currentTransfers = remember(transferRows, auth.accountId, destination?.id) {
        transferRows.filter { it.accountId == auth.accountId && it.chatId == destination?.id }
    }
    val backgroundActivity = remember(busy, freeSpace.scanning, freeSpace.scanned, freeSpace.total,
        mediaRefreshing, viewing, currentTransfers) {
        val liveTransfers = currentTransfers.filter { it.state in setOf("QUEUED", "PREPARING", "UPLOADING", "DOWNLOADING", "VERIFYING") }
        val transfer = liveTransfers.minWithOrNull(
            compareBy<TransferEntity> { if (it.state == "QUEUED") 1 else 0 }.thenBy { it.createdAt },
        )
        when {
            freeSpace.scanning -> BackgroundActivityStatus(
                title = "Checking local media",
                detail = "${freeSpace.scanned} of ${freeSpace.total} checked",
                progress = if (freeSpace.total > 0) (freeSpace.scanned.toFloat() / freeSpace.total).coerceIn(0f, 1f) else null,
            )
            mediaRefreshing -> BackgroundActivityStatus("Refreshing device gallery")
            viewing.key.isNotBlank() && viewing.path == null && viewing.error == null -> {
                val file = files.firstOrNull { it.key == viewing.key }
                val label = when (viewing.phase) {
                    com.allen.televault.feature.home.MediaViewPhase.PREPARING -> "Preparing ${file?.name ?: "media"}"
                    com.allen.televault.feature.home.MediaViewPhase.DOWNLOADING -> "Downloading ${file?.name ?: "media"}"
                    com.allen.televault.feature.home.MediaViewPhase.VERIFYING -> "Verifying ${file?.name ?: "media"}"
                    com.allen.televault.feature.home.MediaViewPhase.READY -> "Preparing media"
                }
                BackgroundActivityStatus(label, "${humanSize(viewing.bytes)} of ${humanSize(viewing.total)}",
                    if (viewing.total > 0 && viewing.phase == com.allen.televault.feature.home.MediaViewPhase.DOWNLOADING)
                        (viewing.bytes.toFloat() / viewing.total).coerceIn(0f, 1f) else null)
            }
            transfer != null -> {
                val title = when (transfer.state) {
                    "QUEUED" -> if (transfer.direction == "DOWNLOAD") "Download queued" else "Backup queued"
                    "PREPARING" -> if (transfer.direction == "DOWNLOAD") "Preparing download" else "Preparing backup"
                    "UPLOADING" -> "Uploading"
                    "DOWNLOADING" -> "Downloading"
                    "VERIFYING" -> if (transfer.direction == "DOWNLOAD") "Verifying download" else "Verifying backup"
                    else -> "Working"
                }
                val detail = buildString {
                    append(transfer.name)
                    if (liveTransfers.size > 1) append(" · +${liveTransfers.size - 1} more")
                    if (transfer.totalBytes > 0 && transfer.state !in setOf("QUEUED", "PREPARING")) {
                        append(" · ${humanSize(transfer.transferredBytes)} of ${humanSize(transfer.totalBytes)}")
                    } else if (transfer.state == "QUEUED") append(" · waiting for transfer conditions")
                }
                BackgroundActivityStatus(title, detail,
                    if (transfer.totalBytes > 0 && transfer.state !in setOf("QUEUED", "PREPARING"))
                        (transfer.transferredBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f) else null)
            }
            busy -> BackgroundActivityStatus("Working…")
            else -> null
        }
    }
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
    LaunchedEffect(prefs.onboarded, openAccountSetupAfterOnboarding) {
        if (prefs.onboarded && openAccountSetupAfterOnboarding) {
            openAccountPage = true
            nav.navigate("settings") { launchSingleTop = true }
            openAccountSetupAfterOnboarding = false
        }
    }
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
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it, duration = SnackbarDuration.Short); vm.message.value = null } }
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
            snackbarHost = {
                Box(Modifier.fillMaxSize()) {
                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 72.dp),
                        snackbar = { data ->
                            var dragX by remember(data) { mutableFloatStateOf(0f) }
                            Snackbar(
                                modifier = Modifier
                                    .offset { IntOffset(dragX.roundToInt(), 0) }
                                    .pointerInput(data) {
                                        dragX = 0f
                                        detectHorizontalDragGestures(
                                            onHorizontalDrag = { _, amount -> dragX += amount },
                                            onDragEnd = {
                                                if (abs(dragX) > size.width * .22f) data.dismiss()
                                                dragX = 0f
                                            },
                                            onDragCancel = { dragX = 0f },
                                        )
                                    },
                                action = data.visuals.actionLabel?.let { label ->
                                    { TextButton(onClick = data::performAction) { Text(label) } }
                                },
                                dismissAction = { IconButton(onClick = data::dismiss) { Icon(Icons.Default.Close, contentDescription = "Dismiss") } },
                                content = { Text(data.visuals.message) },
                            )
                        },
                    )
                    BackgroundActivityIndicator(
                        status = backgroundActivity,
                        modifier = Modifier.align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = if (route == "photos") 168.dp else if (route == "files") 84.dp else 16.dp),
                    )
                }
            },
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
                    composable("photos") { PhotosScreen(vm, auth, onConnect = { settings() }, onCloudFile = { detail = it }, selectionModeRequested = requestPhotosSelectionMode, onSelectionModeHandled = { requestPhotosSelectionMode = false }, freeUpWorkflowRequested = requestFreeUpWorkflow, onFreeUpWorkflowHandled = { requestFreeUpWorkflow = false }) }
                    composable("files") { DriveScreen(files, managedFolders, destination, auth, vm, onConnect = { settings() }, onFile = { file -> onDriveFileSelected(file, showMedia = { detail = null; driveViewerFile = it }, showDetails = { detail = it }) }) }
                    composable("backup") {
                        val indexedTransfers by vm.backupTransfers.collectAsStateWithLifecycle()
                        val transfers = remember(indexedTransfers, auth.accountId) { indexedTransfers.filter { it.accountId == auth.accountId } }
                        BackupScreen(transfers, vm, auth, destination, busy)
                    }
                    composable("settings") {
                        SettingsScreen(vm, prefs, auth, destination, busy,
                            openAccountPage = openAccountPage,
                            onAccountPageOpened = { openAccountPage = false })
                    }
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

@Composable
private fun BackgroundActivityIndicator(status: BackgroundActivityStatus?, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = status != null,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = modifier,
    ) {
        val current = status ?: return@AnimatedVisibility
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 5.dp,
            shadowElevation = 8.dp,
            modifier = Modifier.widthIn(min = 230.dp, max = 360.dp).fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (current.progress == null) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    CircularProgressIndicator(progress = { current.progress }, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(current.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    current.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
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
internal fun EmptyState(icon: ImageVector, title: String, description: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        action?.invoke()
    }
}

private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))

private fun fileIcon(mime: String): ImageVector = when {
    mime.startsWith("image/") -> Icons.Default.Image
    mime.startsWith("video/") -> Icons.Default.Videocam
    mime.startsWith("audio/") -> Icons.Default.AudioFile
    mime == "application/pdf" -> Icons.Default.PictureAsPdf
    mime.contains("zip") -> Icons.Default.FolderZip
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
}
