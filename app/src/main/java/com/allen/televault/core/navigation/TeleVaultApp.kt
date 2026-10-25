package com.allen.televault.core.navigation

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import androidx.navigation.compose.*
import coil3.compose.AsyncImage
import com.allen.televault.BuildConfig
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.Preferences
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.VaultViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class Tab(val route: String, val label: String, val icon: ImageVector)
private val tabs = listOf(Tab("photos", "Photos", Icons.Default.PhotoLibrary), Tab("drive", "Drive", Icons.Default.Folder),
    Tab("transfers", "Transfers", Icons.Default.SwapVert), Tab("settings", "Settings", Icons.Default.Settings))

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
    val indexedTransfers by vm.transfers.collectAsStateWithLifecycle()
    val files = indexedFiles.filter { it.accountId == auth.accountId && it.chatId == destination?.id }
    val transfers = indexedTransfers.filter { it.accountId == auth.accountId }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var detail by remember { mutableStateOf<CloudFileEntity?>(null) }
    var deleting by remember { mutableStateOf<List<CloudFileEntity>>(emptyList()) }
    var saving by remember { mutableStateOf<CloudFileEntity?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = saving; saving = null
        if (uri != null && file != null) vm.export(file, uri)
    }
    fun settings() { nav.navigate("settings") { launchSingleTop = true } }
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
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { TopAppBar(title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                Text("TeleVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }, actions = { IconButton(onClick = { settings() }) {
            Icon(if (auth.step == AuthStep.READY) Icons.Default.AccountCircle else Icons.Default.PersonOutline, "Account and settings")
        } }) },
        bottomBar = { NavigationBar {
            tabs.forEach { tab -> NavigationBarItem(selected = route == tab.route, onClick = {
                nav.navigate(tab.route) { popUpTo(nav.graph.startDestinationId) { saveState = true }; restoreState = true; launchSingleTop = true }
            }, icon = { Icon(tab.icon, tab.label) }, label = { Text(tab.label) }) }
        } },
        floatingActionButton = {
            if (route in listOf("photos", "drive")) ExtendedFloatingActionButton(onClick = {
                if (uploadAllowed()) { if (route == "photos") picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) else documents.launch(arrayOf("*/*")) }
            }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(if (route == "photos") "Back up photos" else "Upload file") })
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            NavHost(nav, startDestination = "photos", modifier = Modifier.weight(1f)) {
                composable("photos") { PhotosScreen(vm, files, transfers, auth, onConnect = { settings() }, onCloudFile = { detail = it }) }
                composable("drive") { DriveScreen(files, destination, auth, onConnect = { settings() }, onFile = { detail = it }, onDelete = { deleting = it }) }
                composable("transfers") { TransfersScreen(transfers, vm) }
                composable("settings") { SettingsScreen(vm, prefs, auth, destination, busy) }
            }
        }
    }
    detail?.let { file ->
        val current = files.firstOrNull { it.key == file.key } ?: file
        AlertDialog(onDismissRequest = { detail = null }, icon = { Icon(fileIcon(current.mimeType), null) },
            title = { Text(current.name, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${humanSize(current.size)} · ${current.mimeType}")
                Text("Stored ${date(current.uploadedAt)}\nPrivate Telegram channel · message ${current.messageId}", style = MaterialTheme.typography.bodySmall)
                Text("${if (current.folder.isBlank()) "Root" else current.folder} · Logical app folder", style = MaterialTheme.typography.bodySmall)
                Text("SHA-256\n${current.sha256 ?: "Unavailable"}", style = MaterialTheme.typography.labelSmall)
                Button(onClick = { vm.download(current) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Download, null); Spacer(Modifier.width(8.dp)); Text("Download & verify")
                }
                if (current.localPath != null) OutlinedButton(onClick = { saving = current; export.launch(current.name); detail = null }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Save a verified copy…") }
                TextButton(onClick = { detail = null; deleting = listOf(current) }, enabled = !busy) { Text("Delete from cloud", color = MaterialTheme.colorScheme.error) }
            } }, confirmButton = { TextButton(onClick = { detail = null }) { Text("Done") } })
    }
    if (deleting.isNotEmpty()) AlertDialog(onDismissRequest = { deleting = emptyList() },
        title = { Text("Delete ${deleting.size} ${if (deleting.size == 1) "file" else "files"}?") },
        text = { Text("This permanently removes these messages from your Telegram storage. Device originals will stay on your phone. Keep another backup of important files.") },
        confirmButton = { TextButton(onClick = {
            val targets = deleting; deleting = emptyList()
            vm.action("Selected cloud files deleted.") { targets.forEach { vm.repository.delete(it) } }
        }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("Keep files") } })
}

@Composable
private fun Onboarding(onFinish: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("Your files.\nYour cloud.", "Powered by your\nTelegram account.", "Back up\nwhat matters.", "Stay in control.")
    val descriptions = listOf("A considered home for your photos, videos, and documents. Familiar to browse. Simple to keep.",
        "Connect your own account and choose a dedicated private channel for your original files.",
        "Choose photos and documents to back up, track every transfer, and recover your library on another device. Automatic backup is planned for a future release.",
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
private fun ScreenTitle(title: String, subtitle: String) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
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

private data class GalleryItem(val key: String, val name: String, val uri: Any?, val createdAt: Long, val isVideo: Boolean, val status: String, val cloud: CloudFileEntity? = null, val deviceUri: String? = null)

@Composable
private fun PhotosScreen(vm: VaultViewModel, files: List<CloudFileEntity>, transfers: List<TransferEntity>, auth: AuthState, onConnect: () -> Unit, onCloudFile: (CloudFileEntity) -> Unit) {
    val device by vm.devicePhotos.collectAsStateWithLifecycle()
    var source by rememberSaveable { mutableStateOf("All") }
    var viewer by remember { mutableStateOf<GalleryItem?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.loadDevicePhotos() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.loadDevicePhotos() }
    val gallery = remember(files, device, source, transfers) {
        val cloud = if (source == "Device") emptyList() else files.filter { it.mimeType.startsWith("image/") || it.mimeType.startsWith("video/") }.map {
            GalleryItem(it.key, it.name, it.localPath?.let(::File), it.createdAt, it.mimeType.startsWith("video/"), "Stored in cloud", cloud = it)
        }
        val local = if (source == "Cloud") emptyList() else device.map { photo ->
            val transfer = transfers.firstOrNull { it.sourceUri == photo.uri }
            val confirmed = transfer?.takeIf { it.state == "COMPLETED" && photo.modifiedAt <= it.createdAt + 1000 }?.let { operation ->
                files.firstOrNull { (it.key == operation.cloudKey || it.id == operation.id) && it.size == photo.size }
            }
            GalleryItem(photo.uri, photo.name, photo.uri, photo.createdAt, photo.mimeType.startsWith("video/"),
                when { confirmed != null -> "Device & cloud"; transfer?.state == "FAILED" -> "Backup failed"; transfer != null && transfer.state !in setOf("COMPLETED", "CANCELLED") -> "Backing up"; else -> "On device" }, deviceUri = photo.uri)
        }
        (cloud + local).sortedByDescending { it.createdAt }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Your moments", "Original memories, thoughtfully kept.")
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Cloud", "Device").forEach { value -> FilterChip(selected = source == value, onClick = { source = value }, label = { Text(value) }) }
        }
        TextButton(onClick = {
            permission.launch(when {
                Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            })
        }, modifier = Modifier.padding(horizontal = 12.dp)) { Icon(Icons.Default.PhotoLibrary, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Choose device library access") }
        if (gallery.isEmpty()) {
            EmptyState(Icons.Default.PhotoLibrary, "Room for your memories", "Use Back up photos to pick specific photos without library access. To browse device photos here, choose library access above. Cloud photos appear after a verified upload or index rebuild.", Modifier.weight(1f), action = {
                if (auth.step != AuthStep.READY) OutlinedButton(onClick = onConnect) { Text("Connect Telegram") }
            })
        } else {
            LazyVerticalGrid(columns = GridCells.Adaptive(110.dp), contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = 96.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                gallery.groupBy { month(it.createdAt) }.forEach { (month, items) ->
                    item(span = { GridItemSpan(maxLineSpan) }, key = "month:$month") { Text(month, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(16.dp)) }
                    items(items, key = { it.key }) { item ->
                        Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainer).clickable { viewer = item }) {
                            if (item.uri != null) AsyncImage(item.uri, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.Image, null, Modifier.align(Alignment.Center).size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Surface(Modifier.align(Alignment.BottomStart).padding(4.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = .94f), shape = RoundedCornerShape(4.dp)) {
                                Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (item.cloud != null || item.status == "Device & cloud") Icons.Default.CloudDone else Icons.Default.PhoneAndroid, item.status, Modifier.size(14.dp))
                                    if (item.isVideo) Icon(Icons.Default.PlayArrow, "Video", Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    viewer?.let { selected ->
        val initial = gallery.indexOfFirst { it.key == selected.key }.coerceAtLeast(0)
        PhotoViewer(gallery, initial, onDismiss = { viewer = null }, onDownload = { file -> viewer = null; onCloudFile(file) }, onBackup = { uri -> viewer = null; vm.upload(listOf(uri.toUri())) })
    }
}

@Composable
private fun PhotoViewer(items: List<GalleryItem>, initial: Int, onDismiss: () -> Unit, onDownload: (CloudFileEntity) -> Unit, onBackup: (String) -> Unit) {
    if (items.isEmpty()) return
    val pager = rememberPagerState(initialPage = initial) { items.size }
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
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (item.uri != null && !item.isVideo) AsyncImage(item.uri, item.name,
                            Modifier.fillMaxSize().pointerInput(index, pager.currentPage) {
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
                            }.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = offsetX; translationY = offsetY }, contentScale = ContentScale.Fit)
                        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(if (item.isVideo) Icons.Default.Videocam else Icons.Default.CloudDownload, null, Modifier.size(60.dp))
                            Text(if (item.isVideo) "Original video" else "Download the original to preview")
                            item.cloud?.let { file -> Button(onClick = { onDownload(file) }) { Text("Download & file details") } }
                        }
                    }
                }
                val current = items[pager.currentPage]
                Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column { Text(current.status); Text(date(current.createdAt), style = MaterialTheme.typography.bodySmall) }
                    if (current.deviceUri != null) FilledTonalButton(onClick = { onBackup(current.deviceUri) }) { Text("Back up") }
                    else current.cloud?.let { file -> TextButton(onClick = { onDownload(file) }) { Text("Details") } }
                }
            }
        }
    }
}

@Composable
private fun DriveScreen(files: List<CloudFileEntity>, destination: Destination?, auth: AuthState, onConnect: () -> Unit, onFile: (CloudFileEntity) -> Unit, onDelete: (List<CloudFileEntity>) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var grid by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf("Newest") }
    var folder by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    val folders = remember(files) { files.map { it.folder }.filter { it.isNotBlank() }.distinct().sorted() }
    val visible = remember(files, query, sort, folder) {
        files.filter { it.name.contains(query, ignoreCase = true) && (query.isNotEmpty() || it.folder == folder) }
            .let { list -> when (sort) { "Name" -> list.sortedBy { it.name.lowercase() }; "Size" -> list.sortedByDescending { it.size }; else -> list.sortedByDescending { it.uploadedAt } } }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Everything, in place", "${files.size} files · ${humanSize(files.sumOf { it.size })} stored")
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true,
            placeholder = { Text("Search your files") }, leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(12.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Newest", "Name", "Size").forEach { value -> FilterChip(sort == value, onClick = { sort = value }, label = { Text(value) }) }
            IconButton(onClick = { grid = !grid }) { Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, "Toggle file layout") }
        }
        if (selected.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${selected.size} selected", Modifier.weight(1f))
            TextButton(onClick = { onDelete(files.filter { it.key in selected }); selected = emptySet() }) { Text("Delete") }
            TextButton(onClick = { selected = emptySet() }) { Text("Clear") }
        }
        if (folders.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf("") + folders).forEach { value -> FilterChip(folder == value, { folder = value }, label = { Text(value.ifBlank { "Root" }) }, leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(16.dp)) }) }
        }
        if (visible.isEmpty()) EmptyState(Icons.Default.FolderOpen, if (query.isNotBlank()) "No matching files" else "A home for every file",
            if (query.isNotBlank()) "Try another filename." else "Choose Upload file to keep original documents, photos, videos, and more in your private storage.", Modifier.weight(1f), action = {
                if (auth.step != AuthStep.READY || destination == null) OutlinedButton(onClick = onConnect) { Text("Set up storage") }
            })
        else if (grid) LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 96.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(visible, key = { it.key }) { file ->
                Surface(shape = RoundedCornerShape(12.dp), color = if (file.key in selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.combinedClickable(onClick = { if (selected.isEmpty()) onFile(file) else selected = toggle(selected, file.key) }, onLongClick = { selected = toggle(selected, file.key) })) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(fileIcon(file.mimeType), null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(humanSize(file.size), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
            items(visible, key = { it.key }) { file ->
                ListItem(modifier = Modifier.combinedClickable(onClick = { if (selected.isEmpty()) onFile(file) else selected = toggle(selected, file.key) }, onLongClick = { selected = toggle(selected, file.key) }),
                    headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${humanSize(file.size)} · ${date(file.uploadedAt)}") },
                    leadingContent = { Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp)) { Icon(fileIcon(file.mimeType), null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary) } },
                    trailingContent = {
                        if (selected.isNotEmpty()) Checkbox(file.key in selected, { selected = toggle(selected, file.key) })
                        else IconButton(onClick = { onFile(file) }) { Icon(Icons.Default.MoreVert, "File details and actions") }
                    }, colors = ListItemDefaults.colors(containerColor = if (file.key in selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface))
                HorizontalDivider(Modifier.padding(start = 76.dp, end = 20.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            }
        }
    }
}

@Composable
private fun TransfersScreen(transfers: List<TransferEntity>, vm: VaultViewModel) {
    val active = transfers.count { it.state !in TransferRules.terminal.map { state -> state.name } }
    Column {
        ScreenTitle("On the move", "$active active · ${transfers.count { it.state == "COMPLETED" }} completed")
        if (transfers.isEmpty()) EmptyState(Icons.Default.SwapVert, "All quiet here", "Your uploads and downloads appear here with their actual progress. Manual transfers use your Wi-Fi and charging preferences.", Modifier.weight(1f))
        else LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(transfers, key = { it.id }) { transfer ->
                val state = TransferState.valueOf(transfer.state)
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (transfer.direction == "UPLOAD") Icons.Default.Upload else Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp)); Text(transfer.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            if (state == TransferState.COMPLETED) Icon(Icons.Default.CheckCircle, "Verified completion", tint = MaterialTheme.colorScheme.tertiary)
                        }
                        val fraction = if (transfer.totalBytes > 0) (transfer.transferredBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f) else 0f
                        Text("${transfer.direction.lowercase().replaceFirstChar { it.uppercase() }} · ${state.name.lowercase().replaceFirstChar { it.uppercase() }} · ${humanSize(transfer.totalBytes)}", style = MaterialTheme.typography.bodySmall)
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
}

@Composable
private fun SettingsScreen(vm: VaultViewModel, prefs: Preferences, auth: AuthState, destination: Destination?, busy: Boolean) {
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val cache by vm.cacheBytes.collectAsStateWithLifecycle()
    var create by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var channelId by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
        item { ScreenTitle("Make it yours", "Your account. Your preferences. Your control.") }
        item { SectionLabel("ACCOUNT") }
        item {
            Surface(Modifier.padding(horizontal = 20.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        item { SectionLabel("PRIVATE STORAGE") }
        item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(destination?.let { "${it.title} · ${it.id}" } ?: "No storage channel selected", fontWeight = FontWeight.SemiBold)
                Text("TeleVault uses a private channel owned by you, with only you as a member. Telegram messages hold your files; folders are logical app metadata.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        item { SectionLabel("BACKUP & TRANSFERS") }
        item { SettingToggle("Wi-Fi only", "Queue manual transfers until an unmetered connection is available.", prefs.wifiOnly, vm::wifi, busy) }
        item { SettingToggle("Only while charging", "Apply to newly queued transfers.", prefs.chargingOnly, vm::charging, busy) }
        item { Text("Manual backup is available through the photo picker. Automatic background backup is not available in Phase 1. Device originals are never deleted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        item { SectionLabel("APPEARANCE") }
        item { Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (value, label) -> FilterChip(prefs.theme == value, { vm.theme(value) }, label = { Text(label) }, enabled = !busy) }
        } }
        item { SectionLabel("LOCAL STORAGE") }
        item { ListItem(headlineContent = { Text("Preview cache") }, supportingContent = { Text("${humanSize(cache)} · Session files and verified downloads are kept separately.") }, trailingContent = { TextButton(onClick = vm::clearCache, enabled = !busy) { Text("Clear") } }) }
        item { SectionLabel("ABOUT") }
        item { ListItem(headlineContent = { Text("TeleVault ${BuildConfig.VERSION_NAME}") }, supportingContent = { Text("Independent. Personal. Built around your files.") }, leadingContent = { Icon(Icons.Default.CloudQueue, null) }) }
        item { SettingsLink("Privacy & storage limits", Icons.Default.PrivacyTip) { info = "TeleVault is an independent third-party app, not affiliated with Telegram. Selected files are uploaded directly through your own Telegram account to your approved private channel. Authentication stays in app-private TDLib storage; TeleVault has no separate server, ads, or analytics. Telegram cloud storage is not end-to-end encrypted. Telegram's terms, quotas, API restrictions, and account limits apply. This version uses a conservative 2 GB file limit. Keep an independent backup of important files. Permissions are requested only for browsing your device library; the photo picker needs no broad library access. Uninstalling removes local preferences and session data; recover files by choosing your original channel and rebuilding its index." } }
        item { SettingsLink("Open-source acknowledgements", Icons.Default.Code) { info = "TDLib — Boost Software License 1.0 (Telegram). Kotlin, AndroidX, Jetpack Compose, Material 3, Room, DataStore, WorkManager, Hilt — Apache License 2.0. Coil — Apache License 2.0. Official TDLib source and license are recorded in docs/tdlib. No native TDLib binary is bundled until its provenance and version are verified." } }
    }
    if (create) AlertDialog(onDismissRequest = { create = false }, title = { Text("Create your private storage?") },
        text = { Text("TeleVault will create one private Telegram channel named TeleVault in your account. Only you will be a member. It will check for existing storage first. Do not make this channel public or add other members.") },
        confirmButton = { TextButton(onClick = { create = false; vm.createDestination() }) { Text("Create channel") } }, dismissButton = { TextButton(onClick = { create = false }) { Text("Cancel") } })
    if (logout) AlertDialog(onDismissRequest = { logout = false }, title = { Text("Sign out of Telegram?") }, text = { Text("Active transfers will stop. Cloud files stay in your private channel. Reconnect the same account to access them again.") },
        confirmButton = { TextButton(onClick = { logout = false; vm.logout() }) { Text("Sign out") } }, dismissButton = { TextButton(onClick = { logout = false }) { Text("Stay connected") } })
    info?.let { text -> AlertDialog(onDismissRequest = { info = null }, title = { Text("About TeleVault") }, text = { Text(text, Modifier.verticalScroll(rememberScrollState())) }, confirmButton = { TextButton(onClick = { info = null }) { Text("Done") } }) }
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
