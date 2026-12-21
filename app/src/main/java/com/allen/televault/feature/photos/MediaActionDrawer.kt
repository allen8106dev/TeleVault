package com.allen.televault.feature.photos

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.data.local.GallerySelectionModel
import com.allen.televault.domain.model.humanSize
import com.allen.televault.feature.home.VaultViewModel

@Composable
fun MediaActionDrawer(
    visible: Boolean,
    selection: GallerySelectionModel,
    highlighted: VaultViewModel.MediaAction?,
    addEnabled: Boolean,
    freeUpEnabled: Boolean,
    binEnabled: Boolean,
    downloadEnabled: Boolean,
    shareEnabled: Boolean,
    onAddToAlbum: () -> Unit,
    onFreeUpSpace: () -> Unit,
    onBin: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onSelectAll: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary by selection.summary.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = modifier,
    ) {
        val navInsets = WindowInsets.navigationBars.asPaddingValues()
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("media_action_drawer"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .heightIn(max = 280.dp)
                    .verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = maxOf(navInsets.calculateBottomPadding(), 8.dp)),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${summary.selectedCount} selected · ${humanSize(summary.selectedBytes)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onSelectAll) { Text(if (summary.allSelected) "Deselect all" else "Select all") }
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
                MediaActionButtons(highlighted, addEnabled, freeUpEnabled, binEnabled, downloadEnabled, shareEnabled,
                    onAddToAlbum, onFreeUpSpace, onBin, onDownload, onShare)
            }
        }
    }
}

@Composable
internal fun MediaActionButtons(
    highlighted: VaultViewModel.MediaAction? = null,
    addEnabled: Boolean, freeUpEnabled: Boolean, binEnabled: Boolean,
    downloadEnabled: Boolean, shareEnabled: Boolean,
    onAddToAlbum: () -> Unit, onFreeUpSpace: () -> Unit, onBin: () -> Unit,
    onDownload: () -> Unit, onShare: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (onEdit != null) DrawerAction(icon = Icons.Default.Edit, label = "Edit", enabled = true, selected = false, onClick = onEdit)
        DrawerAction(
            icon = Icons.Default.PhotoAlbum,
            label = "Add to album",
            enabled = addEnabled,
            selected = highlighted == VaultViewModel.MediaAction.AddToAlbum,
            onClick = onAddToAlbum,
        )
        DrawerAction(
            icon = Icons.Default.CleaningServices,
            label = "Free up space",
            enabled = freeUpEnabled,
            selected = highlighted == VaultViewModel.MediaAction.FreeUpSpace,
            onClick = onFreeUpSpace,
        )
        DrawerAction(
            icon = Icons.Default.Delete,
            label = "Bin",
            enabled = binEnabled,
            selected = highlighted == VaultViewModel.MediaAction.Bin,
            onClick = onBin,
        )
        DrawerAction(
            icon = Icons.Default.Download,
            label = "Download",
            enabled = downloadEnabled,
            selected = highlighted == VaultViewModel.MediaAction.Download,
            onClick = onDownload,
        )
        DrawerAction(
            icon = Icons.Default.Share,
            label = "Share",
            enabled = shareEnabled,
            selected = highlighted == VaultViewModel.MediaAction.Share,
            onClick = onShare,
        )
    }
}

@Composable
private fun DrawerAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val content = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = Modifier.testTag("drawer_action_$label")
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(modifier = Modifier.size(52.dp), shape = androidx.compose.foundation.shape.CircleShape,
            color = container, contentColor = content) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null) }
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = content, modifier = Modifier.padding(top = 4.dp))
    }
}
