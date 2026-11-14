package com.allen.televault.data.people

import android.content.Context
import android.util.AtomicFile
import android.util.LruCache
import coil3.SingletonImageLoader
import com.allen.televault.data.local.FaceSampleEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Encrypted, bounded local face crops; independent of the evictable original viewing cache. IO callers only. */
@Singleton
class FacePreviewStore @Inject constructor(@param:ApplicationContext private val context: Context, private val cipher: FaceFeatureCipher) {
    private val root = File(context.noBackupFilesDir, "people-covers")
    private val gate = Mutex()
    private val memory = object : LruCache<String, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()
    private var diskBytes: Long? = null
    private val preferred = mutableMapOf<String, Set<String>>()
    private fun prefix(account: Long, chat: Long) = "${account}_${chat}_"
    private fun identity(face: FaceSampleEntity) = prefix(face.accountId, face.chatId) + MessageDigest.getInstance("SHA-256")
        .digest("face-cover-v1:${face.id}".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun file(face: FaceSampleEntity) = File(root, identity(face) + ".cover")
    internal fun contains(face: FaceSampleEntity) = file(face).isFile
    internal suspend fun prioritize(account: Long, chat: Long, covers: List<FaceSampleEntity>) = gate.withLock {
        preferred[prefix(account, chat)] = covers.map(::identity).toSet()
    }
    internal suspend fun read(face: FaceSampleEntity): ByteArray? = gate.withLock {
        val key = identity(face)
        memory.get(key)?.let { return@withLock it }
        val file = file(face)
        if (!file.isFile) return@withLock null
        if (file.length() !in 29..524316) { file.delete(); diskBytes = null; return@withLock null }
        try {
            cipher.decryptPreview(AtomicFile(file).readFully(), key).also { memory.put(key, it); file.setLastModified(System.currentTimeMillis()) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { file.delete(); diskBytes = null; null }
    }
    internal suspend fun save(face: FaceSampleEntity, bytes: ByteArray, stillIndexed: suspend () -> Boolean) = gate.withLock {
        if (!stillIndexed()) return@withLock
        root.mkdirs()
        val key = identity(face); val target = file(face)
        val encrypted = cipher.encryptPreview(bytes, key)
        val total = diskBytes ?: (root.listFiles()?.sumOf { it.length() } ?: 0L)
        val previous = target.length()
        val atomic = AtomicFile(target); val stream = atomic.startWrite()
        try { stream.write(encrypted); atomic.finishWrite(stream) }
        catch (error: Exception) { atomic.failWrite(stream); throw error }
        diskBytes = total - previous + target.length()
        memory.put(key, bytes)
        if (requireNotNull(diskBytes) > 96L * 1024 * 1024) {
            val keep = preferred.values.flatten().toSet() + memory.snapshot().keys
            // Retain group covers ahead of alternate samples; leave headroom to avoid trimming every write.
            root.listFiles()?.sortedWith(compareBy<File> { it.nameWithoutExtension in keep }.thenBy { it.lastModified() })?.forEach { old ->
                if (requireNotNull(diskBytes) > 80L * 1024 * 1024 && old != target) {
                    val size = old.length()
                    if (old.delete()) { diskBytes = requireNotNull(diskBytes) - size; memory.remove(old.nameWithoutExtension) }
                }
            }
        }
        mutableRevision.value++
    }
    internal suspend fun forget(account: Long, chat: Long) = gate.withLock {
        val prefix = prefix(account, chat)
        preferred.remove(prefix)
        root.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
        memory.snapshot().keys.filter { it.startsWith(prefix) }.forEach(memory::remove)
        SingletonImageLoader.get(context).memoryCache?.let { cache ->
            cache.keys.filter { it.key.startsWith("people-cover-v1:$account:$chat:") }.forEach { cache.remove(it) }
        }
        diskBytes = null
        mutableRevision.value++
    }
}
