package com.allen.televault.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.database.ContentObserver
import android.provider.MediaStore
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.domain.model.DevicePhoto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

data class MediaAccess(val images: Boolean, val videos: Boolean, val selected: Boolean) {
    val any get() = images || videos || selected
    fun full(includeVideos: Boolean) = images && (!includeVideos || videos) && !selected
}

data class MediaGenerationCheckpoint(val version: String, val generation: Long)

/** Shared by work requested from one visible gallery window so hashing has a hard byte budget. */
class GalleryReconciliationBudget(private val maximumBytes: Long = 512L * 1024 * 1024) {
    private val consumedBytes = AtomicLong(0)
    fun reserve(bytes: Long): Boolean {
        if (bytes <= 0 || bytes > maximumBytes) return false
        while (true) {
            val current = consumedBytes.get()
            if (current > maximumBytes - bytes) return false
            if (consumedBytes.compareAndSet(current, current + bytes)) return true
        }
    }
}

class DeviceMediaRepository @Inject constructor(@param:ApplicationContext private val context: Context) {
    val generationSupported: Boolean get() = Build.VERSION.SDK_INT >= 30
    private data class MediaSignature(val uri: String, val size: Long, val modifiedAt: Long, val generation: Long)
    private val hashCache = object : LinkedHashMap<MediaSignature, String>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MediaSignature, String>?) = size > 256
    }

    /** Invalidates the in-memory complete index when local media changes (also covers API 26–29). */
    fun observeChanges(onChange: () -> Unit): AutoCloseable {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = onChange()
            override fun onChange(selfChange: Boolean, uri: Uri?) = onChange()
        }
        val resolver = context.contentResolver
        val uris = listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        uris.forEach { resolver.registerContentObserver(it, true, observer) }
        return AutoCloseable { resolver.unregisterContentObserver(observer) }
    }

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
            // Exclude zero-byte items (thumbnails, incomplete downloads, empty stubs).
            conditions += "${MediaStore.MediaColumns.SIZE} > 0"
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
        // Keep the complete lightweight MediaStore index so Photos selection, month controls,
        // and Select All describe the actual accessible gallery rather than a visible window.
        scan(videos = true) { result += it }
        return withContext(Dispatchers.Default) { result.sortedByDescending { it.createdAt } }
    }

    /** Fresh MediaStore lookup used immediately before verification and deletion. */
    suspend fun current(uriText: String): DevicePhoto? = withContext(Dispatchers.IO) {
        val item = uriText.toUri()
        if (item.authority != MediaStore.AUTHORITY) return@withContext null
        val collection = when {
            "images" in item.pathSegments -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "video" in item.pathSegments -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> return@withContext null
        }
        val columns = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Images.ImageColumns.DATE_TAKEN,
            MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
        if (Build.VERSION.SDK_INT >= 30) columns += MediaStore.MediaColumns.GENERATION_MODIFIED
        val cursor = context.contentResolver.query(item, columns.toTypedArray(), null, null, null)
            ?: throw SecurityException("Android did not allow this media item to be checked.")
        cursor.use { if (!it.moveToFirst()) null else it.toDevicePhoto(collection) }
    }

    /** Does not consult the gallery's metadata-keyed hash cache. */
    suspend fun sha256Fresh(photo: DevicePhoto): String? = withContext(Dispatchers.IO) {
        if (photo.size <= 0 || photo.size > MAX_RECONCILIATION_FILE_BYTES) return@withContext null
        val digest = MessageDigest.getInstance("SHA-256")
        var bytesRead = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        context.contentResolver.openInputStream(photo.uri.toUri())?.use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                bytesRead += count
                if (bytesRead > photo.size || bytesRead > MAX_RECONCILIATION_FILE_BYTES) return@withContext null
                digest.update(buffer, 0, count)
            }
        } ?: return@withContext null
        if (bytesRead != photo.size) null else digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun invalidateReconciliationHashes() = synchronized(hashCache) { hashCache.clear() }

    /** Hash local bytes on IO; metadata only narrows candidates and never establishes a match. */
    suspend fun sha256(photo: DevicePhoto, budget: GalleryReconciliationBudget? = null): String? = withContext(Dispatchers.IO) {
        if (photo.size <= 0 || photo.size > MAX_RECONCILIATION_FILE_BYTES) return@withContext null
        val signature = MediaSignature(photo.uri, photo.size, photo.modifiedAt, photo.generationModified)
        synchronized(hashCache) { hashCache[signature] }?.let { return@withContext it }
        if (budget != null && !budget.reserve(photo.size)) return@withContext null
        val digest = MessageDigest.getInstance("SHA-256")
        var bytesRead = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        context.contentResolver.openInputStream(photo.uri.toUri())?.use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                bytesRead += count
                if (bytesRead > MAX_RECONCILIATION_FILE_BYTES || bytesRead > photo.size) return@withContext null
                digest.update(buffer, 0, count)
            }
        } ?: return@withContext null
        if (bytesRead != photo.size) return@withContext null
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }.also { synchronized(hashCache) { hashCache[signature] = it } }
    }

    /**
     * Resolves a cloud-only gallery row by querying bounded same-size media candidates and then
     * comparing SHA-256. Name/MIME are candidate filters only; neither can mark a match.
     */
    suspend fun findLocalContentMatch(file: CloudFileEntity, budget: GalleryReconciliationBudget): DevicePhoto? = withContext(Dispatchers.IO) {
        if (file.size <= 0 || file.size > MAX_RECONCILIATION_FILE_BYTES || !isSha256(file.sha256)) return@withContext null
        val access = access()
        val collection = when {
            file.mimeType.startsWith("image/") && (access.images || access.selected) -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            file.mimeType.startsWith("video/") && (access.videos || access.selected) -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> return@withContext null
        }
        val candidates = linkedMapOf<String, DevicePhoto>()
        // Exact names are searched first only to prioritize likely candidates. A SHA-256 match is
        // still required, and the second query covers renamed local copies.
        queryReconciliationCandidates(collection, file, includeName = true, candidates, limit = 2)
        for (candidate in candidates.values) {
            currentCoroutineContext().ensureActive()
            if (sha256(candidate, budget) == file.sha256?.lowercase()) return@withContext candidate
        }
        queryReconciliationCandidates(collection, file, includeName = false, candidates, limit = MAX_RECONCILIATION_CANDIDATES)
        for (candidate in candidates.values) {
            currentCoroutineContext().ensureActive()
            if (sha256(candidate, budget) == file.sha256?.lowercase()) return@withContext candidate
        }
        null
    }

    private fun queryReconciliationCandidates(collection: Uri, file: CloudFileEntity, includeName: Boolean,
        candidates: MutableMap<String, DevicePhoto>, limit: Int) {
        if (candidates.size >= limit) return
        val columns = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Images.ImageColumns.DATE_TAKEN,
            MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
        if (Build.VERSION.SDK_INT >= 30) columns += MediaStore.MediaColumns.GENERATION_MODIFIED
        val conditions = mutableListOf("${MediaStore.MediaColumns.SIZE} = ?")
        val args = mutableListOf(file.size.toString())
        // Restrict the provider query to media class; MIME is checked again on the returned row.
        conditions += "${MediaStore.MediaColumns.MIME_TYPE} LIKE ?"
        args += if (file.mimeType.startsWith("image/")) "image/%" else "video/%"
        if (includeName) {
            conditions += "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
            args += file.name
        }
        val cursor = context.contentResolver.query(collection, columns.toTypedArray(), conditions.joinToString(" AND "),
            args.toTypedArray(), "${MediaStore.MediaColumns.DATE_ADDED} DESC") ?: return
        cursor.use {
            var scanned = 0
            while (it.moveToNext() && candidates.size < limit && scanned++ < limit) {
                val mime = it.getString(2) ?: continue
                if (mime != file.mimeType) continue
                val row = it.toDevicePhoto(collection)
                candidates.putIfAbsent(row.uri, row)
            }
        }
    }

    private fun Cursor.toDevicePhoto(collection: Uri): DevicePhoto = DevicePhoto(
        ContentUris.withAppendedId(collection, getLong(0)).toString(), getString(1) ?: "Photo",
        getString(2) ?: "application/octet-stream",
        getLong(6).takeIf { it > 0 } ?: getLong(3) * 1000,
        getLong(4), getLong(5) * 1000, getString(7) ?: "Other",
        if (Build.VERSION.SDK_INT >= 30) getLong(8) else 0,
    )

    private fun isSha256(value: String?): Boolean = value?.matches(Regex("(?i)[0-9a-f]{64}")) == true

    private companion object {
        const val MAX_RECONCILIATION_CANDIDATES = 8
        const val MAX_RECONCILIATION_FILE_BYTES = 512L * 1024 * 1024
    }
}
