package com.allen.televault.data.local

import android.os.Build
import android.os.CancellationSignal
import android.util.Size
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.Dimension
import com.allen.televault.domain.model.DevicePhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Grid-only model: never lets a small system preview satisfy an original/viewer request. */
internal data class DeviceGridThumbnail(val photo: DevicePhoto) {
    class CacheKey : Keyer<DeviceGridThumbnail> {
        override fun key(data: DeviceGridThumbnail, options: Options): String = with(data.photo) {
            "device-grid:$uri:$size:$modifiedAt:$generationModified"
        }
    }

    class Factory : Fetcher.Factory<DeviceGridThumbnail> {
        private val decodes = Semaphore(2)

        @RequiresApi(Build.VERSION_CODES.Q)
        override fun create(data: DeviceGridThumbnail, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
            com.allen.televault.core.common.InteractiveWorkBudget.shared.beforePreviewDecode()
            decodes.withPermit {
                withContext(Dispatchers.IO) {
                    val width = (options.size.width as? Dimension.Pixels)?.px ?: 256
                    val height = (options.size.height as? Dimension.Pixels)?.px ?: 256
                    val signal = CancellationSignal()
                    val bitmap = suspendCancellableCoroutine<android.graphics.Bitmap> { continuation ->
                        continuation.invokeOnCancellation { signal.cancel() }
                        try {
                            val loaded = options.context.contentResolver.loadThumbnail(
                                data.photo.uri.toUri(), Size(width.coerceIn(64, 512), height.coerceIn(64, 512)), signal,
                            )
                            continuation.resume(loaded) { _, value, _ -> value.recycle() }
                        } catch (error: Exception) { if (continuation.isActive) continuation.resumeWithException(error) }
                    }
                    ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
                }
            }
        }
    }
}
