package com.allen.televault.feature.files

import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.core.net.toUri
import androidx.navigation.compose.*
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.supportsInAppMediaViewer
import com.allen.televault.feature.home.isVideo
import com.allen.televault.feature.home.VaultViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.feature.photos.PhotoViewer
import com.allen.televault.core.navigation.EmptyState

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

private fun fileIcon(mime: String): ImageVector = when { mime.startsWith("image/") -> Icons.Default.Image; mime.startsWith("video/") -> Icons.Default.Videocam; mime.startsWith("audio/") -> Icons.Default.AudioFile; mime == "application/pdf" -> Icons.Default.PictureAsPdf; mime.contains("zip") -> Icons.Default.FolderZip; else -> Icons.AutoMirrored.Filled.InsertDriveFile }
private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
