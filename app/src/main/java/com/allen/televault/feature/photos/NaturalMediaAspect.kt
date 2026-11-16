package com.allen.televault.feature.photos

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Reads only an available local original/preview. Never downloads a cloud original for layout. */
@Composable
internal fun naturalMediaAspect(item: GalleryItem, preview: Any?, enabled: Boolean): Float {
    val context = LocalContext.current
    val ratio by produceState(1f, item.key, preview, enabled) {
        if (!enabled) return@produceState
        value = withContext(Dispatchers.IO) {
            val original = (item.uri as? File)?.takeIf { it.isFile }?.path
            val path = item.deviceUri ?: original ?: preview?.toString() ?: return@withContext 1f
            val uri = if (path.startsWith("content:") || path.startsWith("file:")) Uri.parse(path) else Uri.fromFile(File(path))
            runCatching {
                if (item.isVideo && (item.deviceUri != null || original != null)) {
                    val reader = MediaMetadataRetriever()
                    try {
                        reader.setDataSource(context, uri)
                        val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloatOrNull() ?: 0f
                        val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloatOrNull() ?: 0f
                        val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        if (rotation % 180 != 0) height / width else width / height
                    } finally { reader.release() }
                } else {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    val rotation = runCatching {
                        context.contentResolver.openInputStream(uri)?.use {
                            android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
                        }
                    }.getOrNull()
                    if (rotation != null && rotation in 5..8) options.outHeight.toFloat() / options.outWidth else options.outWidth.toFloat() / options.outHeight
                }
            }.getOrDefault(1f).takeIf { it.isFinite() && it > 0 } ?: 1f
        }
    }
    return ratio
}
