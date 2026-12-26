package com.allen.televault.core.navigation

import androidx.compose.animation.core.tween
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
import com.allen.televault.feature.files.documentViewIntent
import com.allen.televault.feature.home.resolvedMimeType
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.content.ClipData
import android.content.ActivityNotFoundException
import kotlinx.coroutines.CancellationException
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
    DrawerTab("files", "Drive", Icons.Default.Folder),
    DrawerTab("backup", "Backup", Icons.Default.Backup),
    DrawerTab("settings", "Settings", Icons.Default.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeleVaultApp(vm: VaultViewModel, prefs: Preferences) {
    if (prefs.onboarded) {
        VaultNavigation(vm, prefs)
    } else {
        Onboarding(onFinish = { vm.completeOnboarding() }, onSkip = { vm.browseWithoutSetup() })
    }
}

@Composable
private fun TransferNotificationPermission(vm: VaultViewModel) {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(vm) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            vm.shouldAskForNotifications()) {
            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultNavigation(vm: VaultViewModel, prefs: Preferences) {
    val nav = rememberNavController()
    var setupPresented by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(prefs.setupPending) {
        if (prefs.setupPending && !setupPresented) {
            setupPresented = true
            nav.navigate("settings") { launchSingleTop = true }
        }
    }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "photos"
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val accountInfo by vm.accountInfo.collectAsStateWithLifecycle()
    var showAccountPanel by rememberSaveable { mutableStateOf(false) }
    var requestPhotosSelectionMode by rememberSaveable { mutableStateOf(false) }
    var requestFreeUpWorkflow by rememberSaveable { mutableStateOf(false) }
    var detail by remember(auth.accountId, destination?.id) { mutableStateOf<CloudFileEntity?>(null) }
    var driveViewerFile by remember(auth.accountId, destination?.id) { mutableStateOf<CloudFileEntity?>(null) }
    var saving by remember(auth.accountId, destination?.id) { mutableStateOf<CloudFileEntity?>(null) }
    var settingsSectionRequest by remember { mutableStateOf<String?>(null) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    if (auth.step == AuthStep.READY && route != "backup") TransferNotificationPermission(vm)
    var openingDocument by remember(auth.accountId, destination?.id) { mutableStateOf<CloudFileEntity?>(null) }
    var documentJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    DisposableEffect(auth.accountId, destination?.id) { onDispose { documentJob?.cancel() } }
    fun openDocument(file: CloudFileEntity) {
        if (openingDocument != null) return
        openingDocument = file
        documentJob = scope.launch {
            try {
                val uri = vm.prepareShareUri(file)
                if (vm.auth.value.accountId != file.accountId || vm.destination.value?.id != file.chatId) return@launch
                val intent = documentViewIntent(file, uri)
                if (context.packageManager.queryIntentActivities(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).isEmpty())
                    vm.message.value = "No installed app can open this file type. Install a compatible viewer, then try again."
                else context.startActivity(Intent.createChooser(intent, "Open ${file.name}"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: ActivityNotFoundException) { vm.message.value = "No installed app can open this file type." }
            catch (_: Exception) { vm.message.value = "This file could not be prepared. Check your connection and try again." }
            finally { openingDocument = null }
        }
    }
    LaunchedEffect(auth.accountId, destination?.id) { driveViewerFile = null; detail = null; saving = null }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = saving; saving = null
        if (uri != null && file != null) vm.export(file, uri)
    }
    fun navigateDrawer(tabRoute: String) {
        // An explicit destination always wins over the one-time setup suggestion.
        setupPresented = true
        scope.launch { drawerState.close() }
        nav.openPrimaryDestination(tabRoute)
    }
    fun settings() {
        settingsSectionRequest = if (auth.step != AuthStep.READY) "Account" else "Private Storage"
        navigateDrawer("settings")
    }
    fun uploadAllowed(): Boolean {
        if (auth.step != AuthStep.READY || destination == null) {
            vm.message.value = "Connect Telegram and choose your private storage in Settings first."
            settings(); return false
        }
        return true
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.upload(it) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { vm.upload(it) }
    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(text, duration = if (text.length > 85) SnackbarDuration.Long else SnackbarDuration.Short)
        vm.message.compareAndSet(text, null)
    }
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
                    NavigationDrawerItem(label = { Text(tab.label, style = MaterialTheme.typography.labelLarge) }, selected = route == tab.route, onClick = { navigateDrawer(tab.route) }, icon = { Icon(tab.icon, contentDescription = null) }, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("nav_${tab.route}"))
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
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 12.dp, end = 12.dp).widthIn(max = 520.dp),
                        snackbar = { data ->
                            var dragX by remember(data) { mutableFloatStateOf(0f) }
                            Snackbar(
                                shape = RoundedCornerShape(18.dp),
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
                }
            },
            topBar = {
                TopAppBar(
                    title = { Text(drawerTabs.firstOrNull { it.route == route }?.label ?: "TeleVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = { IconButton(onClick = { scope.launch { drawerState.open() } }, modifier = Modifier.testTag("hamburger_button")) { Icon(Icons.Default.Menu, contentDescription = "Open navigation drawer") } },
                    actions = { AccountProfileButton(accountInfo = accountInfo, onClick = { showAccountPanel = true }, modifier = Modifier.padding(end = 8.dp)) }
                )
            },
            floatingActionButton = {
                if (route == "files") ExtendedFloatingActionButton(onClick = { if (uploadAllowed()) documents.launch(arrayOf("*/*")) }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Upload files") })
            },
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
                Box(Modifier.fillMaxWidth().height(4.dp)) { if (busy && route != "backup") LinearProgressIndicator(Modifier.fillMaxWidth()) }
                NavHost(nav, startDestination = "photos", modifier = Modifier.weight(1f),
                    enterTransition = { fadeIn(tween(160)) },
                    exitTransition = { fadeOut(tween(90)) },
                    popEnterTransition = { fadeIn(tween(160)) },
                    popExitTransition = { fadeOut(tween(90)) },
                ) {
                    composable("photos") { PhotosScreen(vm, auth, onConnect = { settings() }, onCloudFile = { detail = it }, selectionModeRequested = requestPhotosSelectionMode, onSelectionModeHandled = { requestPhotosSelectionMode = false }, freeUpWorkflowRequested = requestFreeUpWorkflow, onFreeUpWorkflowHandled = { requestFreeUpWorkflow = false }, onAddPhotos = {
                        if (uploadAllowed()) picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }) }
                    composable("files") {
                        key(auth.accountId, destination?.id) {
                            FilesRoute(vm, destination, auth, onConnect = { settings() }, onFile = { file -> onDriveFileSelected(file, showMedia = { detail = null; driveViewerFile = it }, showDetails = ::openDocument) }, onDetails = { detail = it })
                        }
                    }
                    composable("backup") {
                        val indexedTransfers by vm.backupTransfers.collectAsStateWithLifecycle()
                        val transfers = remember(indexedTransfers, auth.accountId, destination?.id) {
                            com.allen.televault.feature.backup.TransferFilter.forStorage(indexedTransfers, auth.accountId, destination?.id)
                        }
                        BackupScreen(transfers, vm, auth, destination, busy, onSetupStorage = { settings() })
                    }
                    composable("settings") {
                        SettingsScreen(
                            vm, prefs, auth, destination, busy,
                            initialSection = when { auth.step != AuthStep.READY -> "Account"; destination == null -> "Private Storage"; else -> null },
                            requestedSection = settingsSectionRequest,
                            onSectionRequestHandled = { settingsSectionRequest = null },
                            onSetupFinished = { backup ->
                                vm.completeSetup { navigateDrawer(if (backup) "backup" else "photos") }
                            },
                        )
                    }
                }
            }
        }
        if (openingDocument != null) AlertDialog(onDismissRequest = { documentJob?.cancel() },
            title = { Text("Opening document") }, text = { Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(12.dp)); Text("Preparing ${openingDocument?.name.orEmpty()}")
            } }, confirmButton = { TextButton(onClick = { documentJob?.cancel() }) { Text("Cancel") } })
        CloudFileOverlays(vm, auth.accountId, destination?.id, detail, driveViewerFile, busy,
            onCloseDetails = { detail = null }, onCloseViewer = { driveViewerFile = null },
            onDownload = { selected -> driveViewerFile = null; detail = selected },
            onExport = { selected -> saving = selected; export.launch(selected.name); detail = null })
        AccountPanelOverlay(visible = showAccountPanel, onDismiss = { showAccountPanel = false }, vm = vm, onNavigateToPhotosAndSelect = { showAccountPanel = false; navigateDrawer("photos"); requestFreeUpWorkflow = true; requestPhotosSelectionMode = false }, onNavigateToBackupSettings = { showAccountPanel = false; navigateDrawer("backup") })
    }
}

/** Catalog updates belong to Files and open overlays, not the entire navigation host. */
@Composable
private fun FilesRoute(vm: VaultViewModel, destination: Destination?, auth: AuthState,
    onConnect: () -> Unit, onFile: (CloudFileEntity) -> Unit, onDetails: (CloudFileEntity) -> Unit) {
    val snapshot by vm.filesSnapshot.collectAsStateWithLifecycle()
    val folderIndex by vm.folders.collectAsStateWithLifecycle()
    val files = if (snapshot.loadedFor(auth.accountId, destination?.id ?: 0L)) snapshot.items else emptyList()
    val folders = remember(folderIndex, auth.accountId, destination?.id) {
        folderIndex.filter { it.accountId == auth.accountId && it.chatId == destination?.id }
    }
    DriveScreen(files, folders, destination, auth, vm, onConnect, onFile, onDetails)
}

@Composable
private fun CloudFileOverlays(vm: VaultViewModel, account: Long, chat: Long?, detail: CloudFileEntity?,
    viewer: CloudFileEntity?, busy: Boolean, onCloseDetails: () -> Unit, onCloseViewer: () -> Unit,
    onDownload: (CloudFileEntity) -> Unit, onExport: (CloudFileEntity) -> Unit) {
    if (detail == null && viewer == null) return
    val snapshot by vm.filesSnapshot.collectAsStateWithLifecycle()
    val files = if (snapshot.loadedFor(account, chat ?: 0L)) snapshot.items else emptyList()
    detail?.takeIf { it.accountId == account && it.chatId == chat }?.let { file ->
            val current = files.firstOrNull { it.key == file.key } ?: file
            var showVerification by remember(file.key) { mutableStateOf(false) }
            AlertDialog(onDismissRequest = onCloseDetails, icon = { Icon(fileIcon(current.mimeType), null) }, title = { Text(current.name, maxLines = 3, overflow = TextOverflow.Ellipsis) }, text = { Column(Modifier.verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${humanSize(current.size)} \u00b7 ${current.mimeType}")
                Text("Stored ${date(current.uploadedAt)}", style = MaterialTheme.typography.bodySmall)
                Text(if (current.folder.isBlank()) "Drive" else current.folder, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { vm.download(current) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(8.dp)); Text("Download") }
                if (current.localPath != null) OutlinedButton(onClick = { vm.open(current) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Open") }
                if (current.localPath != null) OutlinedButton(onClick = { onExport(current) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Save a copy\u2026") }
                TextButton(onClick = { showVerification = !showVerification }) { Text(if (showVerification) "Hide verification details" else "Verification details") }
                if (showVerification) {
                    Text("Downloads are checked against the original size and SHA-256 before opening or sharing.", style = MaterialTheme.typography.bodySmall)
                    Text("Message ${current.messageId}\nSHA-256\n${current.sha256 ?: "Unavailable"}", style = MaterialTheme.typography.labelSmall)
                }
            } }, confirmButton = { TextButton(onClick = onCloseDetails) { Text("Done") } })
        }
    DriveMediaViewerLayer(viewer?.takeIf { it.accountId == account && it.chatId == chat }, files, vm,
        onDismiss = onCloseViewer, onDownload = onDownload)
}

@Composable
private fun Onboarding(onFinish: () -> Unit, onSkip: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)) {
            Spacer(Modifier.height(28.dp))
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(24.dp)) {
                Icon(Icons.Default.CloudQueue, null, Modifier.padding(20.dp).size(44.dp))
            }
            Text("TeleVault", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            Text("Keep your photos and files together in a private Telegram channel.",
                style = MaterialTheme.typography.titleLarge)
            Text("You choose what to back up. Automatic backup starts only when you turn it on.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onFinish, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                Text("Get started")
                Spacer(Modifier.width(10.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null)
            }
            TextButton(onClick = onSkip, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Skip") }
            Text("TeleVault is independent of Telegram. Telegram limits apply. Cloud files are not end-to-end encrypted. Keep a second copy of important files.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
