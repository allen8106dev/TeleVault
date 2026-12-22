package com.allen.televault.feature.photos

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.gif.repeatCount
import coil3.size.Precision
import coil3.size.Scale
import com.allen.televault.data.local.DeviceGridThumbnail

/** Preview and display requests must never satisfy each other. Include the content version even
 * when MediaStore reuses a URI or a cloud message's document changes. */
internal fun GalleryItem.mediaIdentity(): String {
    val local = deviceUri
    if (local != null) return "local:$local:$size:${devicePhoto?.modifiedAt}:${devicePhoto?.generationModified}"
    return cloud?.let { "cloud:${it.accountId}:${it.chatId}:${it.messageId}:${it.id}:${it.sha256}:${it.size}" }
        ?: "item:$key:$createdAt:$size"
}

internal fun GalleryItem.previewKey() = "preview:${mediaIdentity()}"

/** A warm tile can draw its pixels on its first frame without scheduling a request. */
internal fun GalleryItem.cachedPreview(loader: ImageLoader): android.graphics.Bitmap? {
    val image = loader.memoryCache?.get(MemoryCache.Key(previewKey()))?.image as? BitmapImage
    return image?.bitmap?.takeUnless { it.isRecycled }
}

internal fun GalleryItem.previewRequest(context: Context, fallback: Any): ImageRequest {
    val photo = devicePhoto
    val model = if (Build.VERSION.SDK_INT >= 29 && photo != null && deviceUri == photo.uri)
        DeviceGridThumbnail(photo) else fallback
    return ImageRequest.Builder(context).data(model)
        .size(384).scale(Scale.FIT).precision(Precision.INEXACT)
        .memoryCacheKey(previewKey()).build()
}

/** Same request across the timeline, memories, albums, search, and the viewer's first frame. */
@Composable
internal fun galleryThumbnailModel(item: GalleryItem?, fallback: Any?): Any? {
    val context = LocalContext.current
    return remember(context, item, fallback) {
        if (item != null && fallback != null) item.previewRequest(context, fallback) else fallback
    }
}

/** Match the viewport with a bounded decode. A pinch can request one higher-detail level. */
internal fun GalleryItem.displayRequest(context: Context, source: Any, side: Int): ImageRequest =
    ImageRequest.Builder(context).data(source).size(side).scale(Scale.FIT).precision(Precision.INEXACT)
        .memoryCacheKey("display:$side:${mediaIdentity()}").repeatCount(-1).build()

internal fun displaySide(width: Int, height: Int, detail: Boolean): Int {
    val screen = maxOf(width, height).coerceIn(640, 2048)
    return if (detail) (screen * 2).coerceAtMost(3072) else screen
}

/** One row in the direction of travel, up to two when the viewport settles. */
internal fun nearbyPhotos(first: Int, last: Int, count: Int, columns: Int, forward: Boolean, moving: Boolean): IntProgression {
    if (count <= 0 || first !in 0 until count || last !in first until count) return IntRange.EMPTY
    val ahead = columns.coerceIn(1, 4) * if (moving) 1 else 2
    return if (forward) last + 1..minOf(count - 1, last + ahead)
        else first - 1 downTo maxOf(0, first - ahead)
}
