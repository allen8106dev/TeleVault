package com.allen.televault.feature.files

import com.allen.televault.core.common.pageEntrance
import android.net.Uri
import android.content.Intent
import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.navigation.compose.*
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.supportsInAppMediaViewer
import com.allen.televault.feature.home.isVideo
import com.allen.televault.feature.home.isAudio
import com.allen.televault.feature.home.resolvedMimeType
import com.allen.televault.feature.home.VaultViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.feature.photos.PhotoViewer
import com.allen.televault.core.navigation.EmptyState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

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
    if (current.isAudio()) {
        key(current.key) { AudioPlayerDialog(current, vm, onDismiss, onDownload) }
        return
    }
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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
internal fun DriveScreen(files: List<CloudFileEntity>, folders: List<ManagedFolderEntity>, destination: Destination?, auth: AuthState, vm: VaultViewModel, onConnect: () -> Unit, onFile: (CloudFileEntity) -> Unit, onDetails: (CloudFileEntity) -> Unit = onFile) {
    var query by rememberSaveable { mutableStateOf("") }
    var grid by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf("Newest") }
    var kind by rememberSaveable { mutableStateOf(FileKind.ALL) }
    var sortMenu by remember { mutableStateOf(false) }
    var typeMenu by remember { mutableStateOf(false) }
    val starred by vm.starredFiles.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var starredOnly by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var actionFile by remember { mutableStateOf<CloudFileEntity?>(null) }
    var renameFile by remember { mutableStateOf<CloudFileEntity?>(null) }
    var newFileName by remember { mutableStateOf("") }
    var bulkMove by remember { mutableStateOf<List<CloudFileEntity>>(emptyList()) }
    var deleting by remember { mutableStateOf<List<CloudFileEntity>>(emptyList()) }
    var sharing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun toggle(file: CloudFileEntity) {
        if (file.key in selected) selected = selected - file.key
        else if (selected.size < 50) selected = selected + file.key
        else vm.message.value = "Choose up to 50 files in one batch."
    }
    fun open(file: CloudFileEntity) { if (selected.isEmpty()) onFile(file) else toggle(file) }
    fun share(file: CloudFileEntity) {
        if (sharing) return
        sharing = true
        scope.launch {
            try {
                val uri = vm.prepareShareUri(file)
                val intent = Intent(Intent.ACTION_SEND).setType(file.resolvedMimeType()).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newUri(context.contentResolver, file.name, uri) }
                context.startActivity(Intent.createChooser(intent, "Share verified file"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { vm.message.value = "The verified file could not be prepared for sharing. Check your connection and try again." }
            finally { sharing = false }
        }
    }
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    var createDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ManagedFolderEntity?>(null) }
    var moveTarget by remember { mutableStateOf<CloudFileEntity?>(null) }
    var folderName by remember { mutableStateOf("") }
    val current = folders.firstOrNull { it.id == folderId }
    LaunchedEffect(folders, folderId) { if (folderId != null && current == null) folderId = null }
    val currentPath = remember(folders, folderId) { folderId?.let { managedPath(folders, it) }.orEmpty() }
    val children = remember(folders, folderId, query, kind, starredOnly) {
        if (kind != FileKind.ALL || starredOnly) emptyList() else folders.filter {
            if (query.isBlank()) it.parentId == folderId else it.name.contains(query.trim(), ignoreCase = true)
        }.sortedBy { it.name.lowercase() }
    }
    val listState = rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(listState)
    val browsingScope = listOf(query, kind, folderId, currentPath, sort, starredOnly)
    var resolvedScope by remember { mutableStateOf<List<Any?>?>(null) }
    // File rows can be large; Compose effect keys use this wrapper's identity comparison rather
    // than walking every row for equality on unrelated recompositions.
    val filesKey = FilesSnapshotKey(files)
    val visibleSnapshot by produceState<List<CloudFileEntity>?>(null, filesKey, query, kind, folderId, currentPath, sort, starredOnly, starred) {
        if (resolvedScope != browsingScope) {
            if (resolvedScope != null) listState.requestScrollToItem(0)
            value = null
        }
        if (query.isNotBlank()) kotlinx.coroutines.delay(180)
        val next = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            FileBrowsing.visible(if (starredOnly) files.filter { it.key in starred } else files, query, kind, folderId, currentPath, sort, global = starredOnly)
        }
        if (resolvedScope == browsingScope) snapshotFlow { listState.isScrollInProgress }.first { !it }
        value = next
        resolvedScope = browsingScope
    }
    val visible = visibleSnapshot.orEmpty()
    LaunchedEffect(query, kind, folderId, starredOnly) { selected = emptySet() }
    LaunchedEffect(filesKey) {
        val keys = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            files.mapTo(HashSet(files.size)) { it.key }
        }
        selected = selected.intersect(keys)
    }
    BackHandler(enabled = folderId != null || query.isNotEmpty() || kind != FileKind.ALL || selected.isNotEmpty() || starredOnly) {
        when {
            selected.isNotEmpty() -> selected = emptySet()
            query.isNotEmpty() -> query = ""
            starredOnly -> starredOnly = false
            kind != FileKind.ALL -> kind = FileKind.ALL
            else -> folderId = current?.parentId
        }
    }
    val breadcrumbs = remember(folders, folderId) {
        buildList {
            var node = current
            val visited = mutableSetOf<String>()
            while (node != null && visited.add(node.id)) {
                add(node)
                val parentId = node.parentId
                node = folders.firstOrNull { it.id == parentId }
            }
        }.asReversed()
    }
    Column(Modifier.fillMaxSize().pageEntrance(folderId to kind)) {
    if (sharing) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Preparing verified file for sharing…", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall) }
    if (selected.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${selected.size} selected", Modifier.padding(horizontal = 8.dp))
        TextButton(onClick = { selected = emptySet() }) { Text("Cancel") }
        TextButton(onClick = { selected = visible.take(50).map { it.key }.toSet() }) { Text("Select up to 50") }
        TextButton(onClick = { bulkMove = files.filter { it.key in selected } }, enabled = !busy) { Text("Move") }
        TextButton(onClick = { vm.downloadAll(files.filter { it.key in selected }); selected = emptySet() }, enabled = !busy) { Text("Download") }
        TextButton(onClick = { deleting = files.filter { it.key in selected } }, enabled = !busy) { Text("Delete") }
    }
    LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), singleLine = true,
                placeholder = { Text("Search Drive") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear file search") } }, shape = RoundedCornerShape(28.dp))
        }
        if (folderId != null && query.isBlank() && !starredOnly) item {
            Row(Modifier.horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { folderId = current?.parentId }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to parent folder") }
                TextButton(onClick = { folderId = null }) { Text("Drive") }
                breadcrumbs.forEach { folder ->
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp))
                    TextButton(onClick = { folderId = folder.id }) { Text(folder.name, maxLines = 1) }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                val filtered = kind != FileKind.ALL || starredOnly
                Box(Modifier.weight(1f)) {
                    FilterChip(
                        selected = filtered, onClick = { typeMenu = true },
                        label = { Text(when {
                            starredOnly && kind != FileKind.ALL -> "Starred ${kind.label.lowercase()}"
                            starredOnly -> "Starred"
                            filtered -> kind.label
                            else -> "Filter"
                        }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Default.FilterList, null, Modifier.size(18.dp)) },
                    )
                    DropdownMenu(typeMenu, { typeMenu = false }) {
                        DropdownMenuItem(text = { Text("Starred only") },
                            leadingIcon = { Icon(if (starredOnly) Icons.Default.Star else Icons.Default.StarBorder, null) },
                            onClick = { starredOnly = !starredOnly; typeMenu = false })
                        HorizontalDivider()
                        FileKind.entries.forEach { value ->
                            DropdownMenuItem(text = { Text(value.label) },
                                leadingIcon = { if (kind == value) Icon(Icons.Default.Check, null) },
                                onClick = { kind = value; typeMenu = false })
                        }
                        if (filtered) DropdownMenuItem(text = { Text("Clear filters") },
                            onClick = { kind = FileKind.ALL; starredOnly = false; typeMenu = false })
                    }
                }
                Box {
                    IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort files: $sort") }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        listOf("Newest", "Name", "Size").forEach { value -> DropdownMenuItem(text = { Text(value) }, leadingIcon = { if (sort == value) Icon(Icons.Default.Check, null) }, onClick = { sort = value; sortMenu = false }) }
                    }
                }
                IconButton(onClick = { folderName = ""; createDialog = true },
                    enabled = destination != null && auth.step == AuthStep.READY && query.isBlank() && !starredOnly) {
                    Icon(Icons.Default.CreateNewFolder, "New folder")
                }
                IconButton(onClick = { grid = !grid }) { Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, if (grid) "Switch to list view" else "Switch to grid view") }
            }
        }
        if (query.isNotBlank() && visibleSnapshot != null) item { Text("${visible.size} files · ${children.size} folders", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
        if (visibleSnapshot == null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) }
        items(children, key = { "folder:${it.id}" }, contentType = { "folder" }) { child ->
            ListItem(modifier = Modifier.clickable { folderId = child.id; query = "" }, headlineContent = { Text(child.name) },
                supportingContent = { Text("Folder") }, leadingContent = { Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { IconButton(onClick = { renameTarget = child; folderName = child.name }) { Icon(Icons.Default.Edit, "Rename ${child.name}") } })
        }
        if (visibleSnapshot != null && visible.isEmpty() && children.isEmpty()) item {
            EmptyState(Icons.Default.FolderOpen,
                if (query.isNotBlank() || kind != FileKind.ALL || starredOnly) "No matching files" else if (folderId == null) "A home for every file" else "This folder is empty",
                if (query.isNotBlank() || kind != FileKind.ALL || starredOnly) "Try another name or file type." else if (folderId == null) "Upload files or create a folder in your private storage." else "Move files here, or create a folder inside this one.", action = {
                    if (query.isNotBlank() || kind != FileKind.ALL || starredOnly) TextButton(onClick = { query = ""; kind = FileKind.ALL; starredOnly = false }) { Text("Clear filters") }
                    if (auth.step != AuthStep.READY || destination == null) OutlinedButton(onClick = onConnect) { Text("Set up storage") }
                })
        } else if (grid) {
            items(count = (visible.size + 1) / 2,
                key = { index -> visible[index * 2].key }, contentType = { "file-grid-row" }) { rowIndex ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(2) { column ->
                        val file = visible.getOrNull(rowIndex * 2 + column)
                        if (file == null) { Spacer(Modifier.weight(1f)); return@repeat }
                        key(file.key) {
                        Surface(shape = RoundedCornerShape(12.dp), color = if (file.key in selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.weight(1f).combinedClickable(onClick = { open(file) }, onLongClick = { toggle(file) })) {
                            Column(Modifier.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (file.key in selected) Icons.Default.CheckCircle else if (file.key in starred) Icons.Default.Star else fileIcon(file.mimeType), null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                                IconButton(onClick = { actionFile = file }) { Icon(Icons.Default.MoreVert, "Actions for ${file.name}") }
                                }
                                Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                Text(humanSize(file.size), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        }
                    }
                }
            }
        } else {
            items(visible, key = { it.key }, contentType = { "file-row" }) { file ->
                ListItem(modifier = Modifier.combinedClickable(onClick = { open(file) }, onLongClick = { toggle(file) }),
                    headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(remember(file.size, file.uploadedAt, file.folder, query.isNotBlank()) { "${humanSize(file.size)} · ${date(file.uploadedAt)}${if (query.isNotBlank() && file.folder.isNotBlank()) " · ${file.folder}" else ""}" }) },
                    leadingContent = { Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp)) { Icon(if (file.key in selected) Icons.Default.CheckCircle else if (file.key in starred) Icons.Default.Star else fileIcon(file.mimeType), null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary) } },
                    trailingContent = { IconButton(onClick = { actionFile = file }) { Icon(Icons.Default.MoreVert, "Actions for ${file.name}") } },
                    colors = ListItemDefaults.colors(containerColor = if (file.key in selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface))
            }
        }
    }
    }
    actionFile?.let { file -> ModalBottomSheet(onDismissRequest = { actionFile = null }) {
        Column(Modifier.verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()).padding(bottom = 24.dp)) {
            ListItem(
                headlineContent = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
                supportingContent = { Text(humanSize(file.size)) },
                leadingContent = { Icon(fileIcon(file.mimeType), null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = {
                    IconButton(onClick = { actionFile = null; vm.starFile(file, file.key !in starred) }, enabled = !busy) {
                        Icon(if (file.key in starred) Icons.Default.Star else Icons.Default.StarBorder,
                            if (file.key in starred) "Remove star" else "Star file", tint = MaterialTheme.colorScheme.primary)
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            FileAction("Download", Icons.Default.Download, !busy) { actionFile = null; vm.download(file) }
            FileAction("Share", Icons.Default.Share, !busy && !sharing) { actionFile = null; share(file) }
            FileAction("Move", Icons.AutoMirrored.Filled.DriveFileMove, !busy) { actionFile = null; moveTarget = file }
            FileAction("Rename", Icons.Default.Edit, !busy) { actionFile = null; renameFile = file; newFileName = file.name }
            FileAction(if (file.key in selected) "Deselect" else "Select", Icons.Default.CheckCircleOutline) { actionFile = null; toggle(file) }
            FileAction("Details", Icons.Default.Info) { actionFile = null; onDetails(file) }
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            FileAction("Delete from cloud", Icons.Default.DeleteOutline, !busy, destructive = true) {
                actionFile = null; deleting = listOf(file)
            }
        Spacer(Modifier.height(16.dp))
        }
    } }
    renameFile?.let { file -> AlertDialog(onDismissRequest = { renameFile = null }, title = { Text("Rename file") }, text = {
        Column { OutlinedTextField(newFileName, { newFileName = it }, singleLine = true, label = { Text("File name") }); Text("Updates the recoverable cloud metadata without uploading bytes again. Keep the extension when possible.", style = MaterialTheme.typography.bodySmall) }
    }, confirmButton = { TextButton(onClick = { renameFile = null; vm.renameFile(file, newFileName) }, enabled = newFileName.isNotBlank() && newFileName.length <= 180 && !busy) { Text("Rename") } }, dismissButton = { TextButton(onClick = { renameFile = null }) { Text("Cancel") } }) }
    if (deleting.isNotEmpty()) AlertDialog(onDismissRequest = { deleting = emptyList() }, title = { Text("Permanently delete ${deleting.size} cloud files?") }, text = {
        Text("This permanently removes the selected Telegram messages and their cloud originals. It cannot be undone. Device originals are kept.\n\n" + deleting.take(5).joinToString("\n") { it.name } + if (deleting.size > 5) "\n…and ${deleting.size - 5} more" else "")
    }, confirmButton = { TextButton(onClick = { val confirmed = deleting; deleting = emptyList(); selected = emptySet(); vm.deleteFiles(confirmed) }, enabled = !busy) { Text("Delete permanently") } }, dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("Keep files") } })
    if (bulkMove.isNotEmpty()) AlertDialog(onDismissRequest = { bulkMove = emptyList() }, title = { Text("Move ${bulkMove.size} files") }, text = {
        FolderMoveChoices(folders, 400.dp, enabled = !busy) { id ->
            val chosen = bulkMove; bulkMove = emptyList(); selected = emptySet(); vm.moveFiles(chosen, id)
        }
    }, confirmButton = { TextButton(onClick = { bulkMove = emptyList() }) { Text("Cancel") } })
    if (createDialog) AlertDialog(onDismissRequest = { createDialog = false }, title = { Text("Create folder") },
        text = { OutlinedTextField(folderName, { folderName = it }, label = { Text("Folder name") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { createDialog = false; vm.createFolder(folderId, folderName) }, enabled = folderName.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = { createDialog = false }) { Text("Cancel") } })
    renameTarget?.let { target -> AlertDialog(onDismissRequest = { renameTarget = null }, title = { Text("Rename folder") },
        text = { OutlinedTextField(folderName, { folderName = it }, label = { Text("Folder name") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { renameTarget = null; vm.renameFolder(target.id, folderName) }, enabled = folderName.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }) }
    moveTarget?.let { file -> AlertDialog(onDismissRequest = { moveTarget = null }, title = { Text("Move ${file.name}") },
        text = { FolderMoveChoices(folders, 420.dp) { id -> moveTarget = null; vm.moveFile(file, id) } },
        confirmButton = { TextButton(onClick = { moveTarget = null }) { Text("Cancel") } }) }
}

@Composable
private fun FolderMoveChoices(folders: List<ManagedFolderEntity>, maxHeight: androidx.compose.ui.unit.Dp,
    enabled: Boolean = true, onMove: (String?) -> Unit) {
    val folderKey = FolderSnapshotKey(folders)
    val snapshot by produceState<Pair<List<ManagedFolderEntity>, List<FolderMoveChoice>>?>(null, folderKey) {
        value = null
        value = folders to kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { folderMoveChoices(folders) }
    }
    val choices = snapshot?.takeIf { it.first === folders }?.second
    val state = rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(state)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight), state = state) {
        item(key = "root") { TextButton(onClick = { onMove(null) }, enabled = enabled) { Text("Drive") } }
        if (choices == null) item(key = "loading") { CircularProgressIndicator(Modifier.size(24.dp)) }
        else items(choices.orEmpty(), key = { "folder:${it.id}" }) { choice ->
            TextButton(onClick = { onMove(choice.id) }, enabled = enabled) { Text(choice.path) }
        }
    }
}

private class FolderSnapshotKey(val folders: List<ManagedFolderEntity>) {
    override fun equals(other: Any?): Boolean = other is FolderSnapshotKey && folders === other.folders
    override fun hashCode(): Int = System.identityHashCode(folders)
}

private class FilesSnapshotKey(val files: List<CloudFileEntity>) {
    override fun equals(other: Any?): Boolean = other is FilesSnapshotKey && files === other.files
    override fun hashCode(): Int = System.identityHashCode(files)
}
private fun managedPath(folders: List<ManagedFolderEntity>, id: String): String {
    return managedFolderPath(folders.associateBy { it.id }, id)
}

private fun fileIcon(mime: String): ImageVector = when { mime.startsWith("image/") -> Icons.Default.Image; mime.startsWith("video/") -> Icons.Default.Videocam; mime.startsWith("audio/") -> Icons.Default.AudioFile; mime == "application/pdf" -> Icons.Default.PictureAsPdf; mime.contains("zip") -> Icons.Default.FolderZip; else -> Icons.AutoMirrored.Filled.InsertDriveFile }
private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))

@Composable
private fun FileAction(label: String, icon: ImageVector, enabled: Boolean = true, destructive: Boolean = false, action: () -> Unit) {
    val color = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = action)
        .heightIn(min = 52.dp).padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Text(label, color = color, style = MaterialTheme.typography.bodyLarge)
    }
}
