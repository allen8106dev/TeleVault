package com.allen.televault.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.allen.televault.data.local.VaultDao
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.domain.media.MediaEdits
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import javax.inject.Inject

data class EditSource(val uri: String, val name: String, val video: Boolean,
    val cloudKey: String? = null, val account: Long = 0, val chat: Long = 0)
data class PreparedEdit(val source: EditSource, val file: File, val preview: Bitmap,
    val width: Int, val height: Int, val durationMs: Long, val alpha: Boolean)

class MediaEditingRepository @Inject constructor(@param:ApplicationContext private val context: Context,
    private val vault: VaultRepository, private val dao: VaultDao, private val preferences: VaultPreferences) {
    private val root get() = File(context.cacheDir, "media_edits")

    suspend fun checkScope(source: EditSource) {
        source.cloudKey?.let { key ->
            check(vault.provider.currentAccountId() == source.account && preferences.destination(source.account) == source.chat) {
                "Storage changed. Reopen the media before editing."
            }
            val current = dao.file(key)
            check(current?.accountId == source.account && current.chatId == source.chat) { "This media is no longer available." }
        }
    }

    suspend fun prepare(source: EditSource): PreparedEdit = withContext(Dispatchers.IO) {
        root.mkdirs()
        // Only disposable editor sessions, never device originals or Telegram's cache.
        root.listFiles()?.filter { it.isDirectory && System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60_000L }
            ?.forEach { it.deleteRecursively() }
        val session = File(root, UUID.randomUUID().toString()).apply { check(mkdir()) }
        val input = File(session, "input.${if (source.video) "mp4" else "image"}")
        var preview: Bitmap? = null
        try {
            checkScope(source)
            suspend fun copy(bytes: java.io.InputStream) {
                input.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = bytes.read(buffer); if (n < 0) break
                        check(session.usableSpace > n + 32L * 1024 * 1024) { "Not enough free storage to prepare this edit." }
                        out.write(buffer, 0, n)
                    }
                }
            }
            val cloud = source.cloudKey
            if (cloud != null) {
                val row = requireNotNull(dao.file(cloud))
                vault.pickerMedia(row) { verified -> verified.inputStream().use { copy(it) } }
                check(com.allen.televault.data.repository.VerifiedMediaCache.valid(input, row.model())) { "The prepared original failed verification." }
            } else {
                require(source.uri.startsWith("content://")) { "This local media is unavailable." }
                requireNotNull(context.contentResolver.openInputStream(source.uri.toUri())).use { copy(it) }
            }
            check(input.length() > 0) { "This media is empty." }
            checkScope(source)
            var duration = 0L
            var width: Int; var height: Int; var alpha = false
            if (source.video) {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(input.path)
                    duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                    width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (rotation % 180 != 0) { val old = width; width = height; height = old }
                    check(duration > 0 && width > 0 && height > 0) { "This video cannot be edited on this device." }
                    preview = frame(reader, width, height, 0)
                } finally { reader.release() }
            } else {
                val header = ByteArray(32)
                input.inputStream().use { it.read(header) }
                val gif = String(header, 0, 6, Charsets.US_ASCII).startsWith("GIF8")
                val animatedWebp = String(header, 8, 4, Charsets.US_ASCII) == "WEBP" &&
                    String(header, 12, 4, Charsets.US_ASCII) == "VP8X" && (header[20].toInt() and 2) != 0
                require(!gif && !animatedWebp) { "Animated-image editing is not available yet. Playback and sharing preserve the animation." }
                preview = PhotoEditRenderer.decode(input, 640)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(input.path, bounds)
                val orientation = android.media.ExifInterface(input.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
                width = if (orientation in 5..8) bounds.outHeight else bounds.outWidth
                height = if (orientation in 5..8) bounds.outWidth else bounds.outHeight
                alpha = requireNotNull(preview).hasAlpha()
            }
            currentCoroutineContext().ensureActive()
            PreparedEdit(source, input, requireNotNull(preview) { "No preview is available for this media." }, width, height, duration, alpha)
        } catch (error: Throwable) {
            preview?.recycle(); session.deleteRecursively(); throw error
        }
    }
    fun previewFrame(media: PreparedEdit, timeMs: Long): Bitmap {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(media.file.path)
            return requireNotNull(frame(reader, media.width, media.height, timeMs)) { "This video frame could not be decoded." }
        } finally { reader.release() }
    }
    private fun frame(reader: MediaMetadataRetriever, width: Int, height: Int, timeMs: Long): Bitmap? {
        val scale = minOf(1f, 960f / width, 960f / height)
        if (Build.VERSION.SDK_INT >= 27) return reader.getScaledFrameAtTime(timeMs * 1000,
            MediaMetadataRetriever.OPTION_CLOSEST, (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
        val decoded = reader.getFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
        val factor = minOf(1f, 960f / decoded.width, 960f / decoded.height)
        return if (factor >= 1) decoded else Bitmap.createScaledBitmap(decoded,
            (decoded.width * factor).toInt().coerceAtLeast(1), (decoded.height * factor).toInt().coerceAtLeast(1), true).also { decoded.recycle() }
    }

    suspend fun save(media: PreparedEdit, edits: MediaEdits, destination: Uri, progress: (Int?) -> Unit) = withContext(Dispatchers.IO) {
        require(destination.scheme == "content" && destination.toString() != media.source.uri)
        val output = File(media.file.parentFile, "output_${UUID.randomUUID()}.${if (media.source.video) "mp4" else if (media.alpha) "png" else "jpg"}")
        var committed = false
        try {
            checkScope(media.source)
            check(output.parentFile!!.usableSpace > media.file.length() + 32L * 1024 * 1024) { "Not enough free storage to save an edited copy." }
            if (media.source.video) VideoEditExporter.export(context, media, edits, output, progress)
            else {
                progress(null)
                val original = PhotoEditRenderer.decode(media.file)
                try {
                    currentCoroutineContext().ensureActive()
                    val bitmap = PhotoEditRenderer.render(original, edits)
                    try { output.outputStream().use { check(bitmap.compress(if (media.alpha) Bitmap.CompressFormat.PNG
                        else Bitmap.CompressFormat.JPEG, 95, it)) { "Could not encode the edited image." } } }
                    finally { bitmap.recycle() }
                } finally { original.recycle() }
            }
            currentCoroutineContext().ensureActive(); checkScope(media.source)
            check(output.isFile && output.length() > 0) { "The editor did not produce a complete file." }
            progress(null)
            requireNotNull(context.contentResolver.openOutputStream(destination, "w")).use { out ->
                output.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer); if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                }
                out.flush()
            }
            currentCoroutineContext().ensureActive(); checkScope(media.source)
            committed = true
        } finally {
            output.delete()
            if (!committed) withContext(NonCancellable + Dispatchers.IO) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }
            }
        }
    }
    suspend fun discard(media: PreparedEdit) = withContext(Dispatchers.IO) {
        // This bitmap was published to Compose. A closing Activity can still have
        // queued draw commands; let GC release its pixels after the last reader.
        media.file.parentFile?.deleteRecursively(); Unit
    }
}
