package com.allen.televault.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.allen.televault.domain.model.DevicePhoto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import javax.inject.Inject

data class MediaAccess(val images: Boolean, val videos: Boolean, val selected: Boolean) {
    val any get() = images || videos || selected
    fun full(includeVideos: Boolean) = images && (!includeVideos || videos) && !selected
}

data class MediaGenerationCheckpoint(val version: String, val generation: Long)

class DeviceMediaRepository @Inject constructor(@param:ApplicationContext private val context: Context) {
    val generationSupported: Boolean get() = Build.VERSION.SDK_INT >= 30

    fun access(): MediaAccess {
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        val images = granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        return MediaAccess(images, if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_VIDEO) else images,
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
    }

    /** MediaStore generation tracking is available from API 30; null signals a safe fallback scan. */
    fun generationCheckpoint(): MediaGenerationCheckpoint? {
        if (!generationSupported) return null
        return runCatching {
            MediaGenerationCheckpoint(
                MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL),
                MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL),
            )
        }.getOrNull()
    }

    /** Only a completed traversal may advance the caller's watermark. */
    suspend fun scan(videos: Boolean, since: Long = 0, generationRange: LongRange? = null,
        maxItems: Int = Int.MAX_VALUE, page: suspend (List<DevicePhoto>) -> Unit) = withContext(Dispatchers.IO) {
        val access = access()
        check(access.any) { "Allow photo library access to discover backups. Individual uploads still work with the system picker." }
        val collections = buildList {
            if (access.images || access.selected) add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            if (videos && (access.videos || access.selected)) add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        }
        for (uri in collections) {
            val conditions = mutableListOf<String>()
            val args = mutableListOf<String>()
            if (generationRange != null && Build.VERSION.SDK_INT >= 30) {
                conditions += "${MediaStore.MediaColumns.GENERATION_MODIFIED} >= ? AND ${MediaStore.MediaColumns.GENERATION_MODIFIED} <= ?"
                args += generationRange.first.toString()
                args += generationRange.last.toString()
            } else {
                conditions += "(${MediaStore.MediaColumns.DATE_MODIFIED} >= ? OR ${MediaStore.MediaColumns.DATE_ADDED} >= ?)"
                val seconds = (since / 1000).toString()
                args += seconds
                args += seconds
            }
            if (Build.VERSION.SDK_INT >= 29) conditions += "${MediaStore.MediaColumns.IS_PENDING} = 0"
            if (Build.VERSION.SDK_INT >= 30) conditions += "${MediaStore.MediaColumns.IS_TRASHED} = 0"
            val columns = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Images.ImageColumns.DATE_TAKEN, MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= 30) columns += MediaStore.MediaColumns.GENERATION_MODIFIED
            val cursor = context.contentResolver.query(uri, columns.toTypedArray(),
                conditions.joinToString(" AND "), args.toTypedArray(), "${MediaStore.MediaColumns.DATE_ADDED} DESC")
                ?: error("Android could not read the media library. The previous scan was preserved.")
            cursor.use {
                var count = 0
                val batch = mutableListOf<DevicePhoto>()
                while (it.moveToNext() && count++ < maxItems) {
                    currentCoroutineContext().ensureActive()
                    batch += DevicePhoto(ContentUris.withAppendedId(uri, it.getLong(0)).toString(), it.getString(1) ?: "Photo",
                        it.getString(2) ?: "application/octet-stream", it.getLong(6).takeIf { t -> t > 0 } ?: it.getLong(3) * 1000,
                        it.getLong(4), it.getLong(5) * 1000, it.getString(7) ?: "Other",
                        if (Build.VERSION.SDK_INT >= 30) it.getLong(8) else 0)
                    if (batch.size == 100) { page(batch.toList()); batch.clear() }
                }
                if (batch.isNotEmpty()) page(batch)
            }
        }
        check(access == access()) { "Media access changed during discovery. Please scan again." }
    }

    suspend fun photos(): List<DevicePhoto> {
        if (!access().any) return emptyList()
        val result = mutableListOf<DevicePhoto>()
        scan(videos = true, maxItems = 500) { result += it }
        return result.sortedByDescending { it.createdAt }.take(500)
    }
}
