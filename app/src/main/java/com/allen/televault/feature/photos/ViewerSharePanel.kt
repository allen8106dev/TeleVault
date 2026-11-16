package com.allen.televault.feature.photos

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class ShareApp(val component: ComponentName, val name: String, val icon: android.graphics.Bitmap)

@Composable
internal fun ViewerSharePanel(mime: String, onClose: () -> Unit, onShare: (ComponentName?) -> Unit) {
    val context = LocalContext.current
    val apps by produceState<List<ShareApp>>(emptyList(), mime) {
        value = withContext(Dispatchers.IO) {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType(mime), PackageManager.MATCH_DEFAULT_ONLY)
                .filter { it.activityInfo.exported && it.activityInfo.packageName != context.packageName }
                .distinctBy { it.activityInfo.packageName }.take(12).mapNotNull { info ->
                    runCatching { ShareApp(ComponentName(info.activityInfo.packageName, info.activityInfo.name),
                        info.loadLabel(context.packageManager).toString(), info.loadIcon(context.packageManager).toBitmap(96, 96)) }.getOrNull()
                }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Share", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close sharing") }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(apps, key = { it.component.flattenToString() }) { app ->
                Column(Modifier.width(80.dp).clickable { onShare(app.component) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.foundation.Image(app.icon.asImageBitmap(), null, Modifier.size(48.dp))
                    Text(app.name, maxLines = 2, style = MaterialTheme.typography.labelMedium)
                }
            }
            item {
                Column(Modifier.width(80.dp).clickable { onShare(null) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.MoreHoriz, null, Modifier.size(48.dp))
                    Text("More apps", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
