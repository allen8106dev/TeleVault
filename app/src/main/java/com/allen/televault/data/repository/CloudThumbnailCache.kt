package com.allen.televault.data.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.allen.televault.domain.model.CloudFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Account-scoped bounded cache for small previews. It never owns/deletes original media. */
class CloudThumbnailCache(private val root: File, private val budget: Long = DEFAULT_BUDGET,
    private val imageValidator: (File) -> Boolean = ::decodeImage,
    private val fallbackWriter: (File, File) -> Boolean = ::writeFallback) {
    private val mutex = Mutex()
    private val downloads = Mutex()
    private var epoch = 0L
    private var initialized = false
    // Only this cache writes previews. External eviction can only lower this estimate.
    private var estimatedBytes: Long? = null

    /** Cache hits never wait behind a Telegram request or a full-original fallback. */
    suspend fun cached(file: CloudFile): File? = withContext(Dispatchers.IO) {
        mutex.withLock { cachedLocked(path(file)) }
    }

    suspend fun get(file: CloudFile, fetch: suspend () -> ByteArray?, fallback: suspend () -> File?): File? = withContext(Dispatchers.IO) {
        val target = path(file)
        val requestEpoch = mutex.withLock {
            cachedLocked(target)?.let { return@withContext it }
            epoch
        }
        downloads.withLock {
            mutex.withLock {
                if (epoch != requestEpoch) return@withContext null
                cachedLocked(target)?.let { return@withContext it }
                if (!initialized) {
                    root.mkdirs()
                    root.listFiles()?.filter { it.isFile && it.extension == "partial" }?.forEach(File::delete)
                    initialized = true
                }
            }
            // Keep slow network/hash work outside the disk lock. Downloads remain serialized.
            val bytes = fetch()?.takeIf { it.size in 1..MAX_ITEM_BYTES }
            if (bytes != null) mutex.withLock {
                if (epoch != requestEpoch) return@withContext null
                publishLocked(target) { partial -> partial.writeBytes(bytes); true }
                    ?.let { return@withContext it }
            }
            val original = fallback() ?: return@withContext null
            mutex.withLock {
                // Clear must win over a request that was already fetching when it started.
                if (epoch != requestEpoch) return@withContext null
                publishLocked(target) { partial -> fallbackWriter(original, partial) }
            }
        }
    }

    private fun cachedLocked(target: File): File? = if (validImage(target)) {
        target.setLastModified(System.currentTimeMillis())
        target
    } else null

    private fun publishLocked(target: File, write: (File) -> Boolean): File? {
        root.mkdirs()
        val partial = File(root, "${target.name}.partial")
        return try {
            if (!write(partial) || !validImage(partial) || partial.length() > budget) null
            else {
                if (target.exists()) {
                    val previous = target.length()
                    if (!target.delete()) return null
                    estimatedBytes = estimatedBytes?.minus(previous)
                }
                val bytes = partial.length()
                val limit = budget - bytes
                if ((estimatedBytes ?: Long.MAX_VALUE) > limit) trimLocked(limit)
                if ((estimatedBytes ?: Long.MAX_VALUE) > limit) return null
                if (!partial.renameTo(target)) null else {
                    estimatedBytes = requireNotNull(estimatedBytes) + bytes
                    target.setLastModified(System.currentTimeMillis())
                    target
                }
            }
        } finally { partial.delete() }
    }

    suspend fun bytes(): Long = withContext(Dispatchers.IO) {
        mutex.withLock { files().sumOf { it.length() }.also { estimatedBytes = it } }
    }
    suspend fun trim() = withContext(Dispatchers.IO) { mutex.withLock { trimLocked(budget) } }
    suspend fun clear() = withContext(Dispatchers.IO) { mutex.withLock {
        epoch++
        estimatedBytes = null
        root.listFiles()?.filter(File::isFile)?.forEach(File::delete)
    } }

    private fun path(file: CloudFile): File {
        val identity = "${file.accountId}:${file.id}"
        val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(root, "$key.thumb")
    }

    private fun files() = root.listFiles()?.filter { it.isFile && it.extension != "partial" } ?: emptyList()
    private fun trimLocked(limit: Long) {
        val entries = files().map { Triple(it, it.length(), it.lastModified()) }
        var size = entries.sumOf { it.second }
        estimatedBytes = size
        if (size <= limit) return
        entries.sortedBy { it.third }.forEach { (file, bytes, _) ->
            if (size > limit) {
                if (file.delete()) size -= bytes
            }
        }
        estimatedBytes = size
    }

    private fun validImage(file: File): Boolean = file.isFile && file.length() in 1..MAX_ITEM_BYTES.toLong() && runCatching { imageValidator(file) }.getOrDefault(false)

    private fun decodeSampled(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    companion object { const val DEFAULT_BUDGET = 32L * 1024 * 1024; const val MAX_ITEM_BYTES = 2 * 1024 * 1024 }
}

private fun decodeImage(file: File): Boolean = runCatching {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    options.outWidth > 0 && options.outHeight > 0
}.getOrDefault(false)

private fun writeFallback(original: File, target: File): Boolean {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(original.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
    val bitmap = BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
    val factor = (maxOf(bitmap.width, bitmap.height) / 512f).coerceAtLeast(1f)
    val resized = if (factor > 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width / factor).toInt().coerceAtLeast(1), (bitmap.height / factor).toInt().coerceAtLeast(1), true) else bitmap
    val success = target.outputStream().use { resized.compress(Bitmap.CompressFormat.JPEG, 82, it) }
    if (resized !== bitmap) resized.recycle()
    bitmap.recycle()
    return success
}
