package com.allen.televault.data.repository

import com.allen.televault.domain.model.CloudFile
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest

/** Private, bounded LRU. A lease protects the displayed file until the viewer closes. */
class VerifiedMediaCache(private val root: File) {
    private val mutex = Mutex()
    private val leases = mutableMapOf<String, Int>()

    private fun cacheFile(file: CloudFile): File {
        val rawExt = file.name.substringAfterLast('.', "").lowercase().takeIf { it.isNotBlank() && it.length <= 8 && it.all(Char::isLetterOrDigit) }
        val ext = rawExt ?: when {
            file.mimeType.startsWith("video/") -> "mp4"
            file.mimeType.startsWith("image/") -> "jpg"
            else -> "media"
        }
        val target = File(root, "${file.accountId}_${file.chatId}_${file.messageId}.$ext")
        val legacy = File(root, "${file.accountId}_${file.chatId}_${file.messageId}.media")
        if (!target.exists() && legacy.exists()) {
            legacy.renameTo(target)
        }
        return target
    }

    /** Reuses a verified viewing copy while preventing cache eviction during the caller's use. */
    suspend fun <T> useIfPresent(file: CloudFile, budget: Long, ready: suspend (File) -> T): T? = withContext(Dispatchers.IO) {
        val cached = mutex.withLock {
            val target = cacheFile(file)
            if (!valid(target, file)) return@withLock null
            target.setLastModified(System.currentTimeMillis())
            leases[target.name] = (leases[target.name] ?: 0) + 1
            target
        } ?: return@withContext null
        try { ready(cached) }
        finally { withContext(NonCancellable) { mutex.withLock {
            val count = (leases[cached.name] ?: 1) - 1
            if (count == 0) leases.remove(cached.name) else leases[cached.name] = count
            trimLocked(budget)
        } } }
    }

    suspend fun <T> use(file: CloudFile, budget: Long, fetch: suspend () -> File, ready: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        val cached = mutex.withLock {
            root.mkdirs()
            val target = cacheFile(file)
            require(!file.sha256.isNullOrBlank()) { "This historical file has no trustworthy content hash and cannot be verified for viewing." }
            require(file.size <= budget) { "This file exceeds the temporary cache limit. Increase it in Settings or use Download in file details." }
            if (!valid(target, file)) {
                target.delete()
                trimLocked((budget - file.size).coerceAtLeast(0))
                check(bytesLocked() + file.size <= budget) { "Close other viewers or increase the cache limit." }
                check(root.usableSpace > file.size + 32L * 1024 * 1024) { "Not enough free storage to view this file safely." }
                val source = fetch()
                check(valid(source, file)) { "Downloaded media failed size or SHA-256 verification. Retry the download." }
                val partial = File(root, "${target.name}.partial")
                try {
                    source.inputStream().use { input -> partial.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer); if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    } }
                    check(valid(partial, file) && partial.renameTo(target)) { "Could not finish the verified media cache." }
                } finally { partial.delete() }
            }
            target.setLastModified(System.currentTimeMillis())
            leases[target.name] = (leases[target.name] ?: 0) + 1
            target
        }
        try { ready(cached) }
        finally { withContext(NonCancellable) { mutex.withLock {
            val count = (leases[cached.name] ?: 1) - 1
            if (count == 0) leases.remove(cached.name) else leases[cached.name] = count
            trimLocked(budget)
        } } }
    }

    suspend fun bytes(): Long = withContext(Dispatchers.IO) { mutex.withLock { bytesLocked() } }
    suspend fun trim(budget: Long) = withContext(Dispatchers.IO) { mutex.withLock { trimLocked(budget) } }
    suspend fun clear() = trim(0)
    private fun bytesLocked() = root.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    private fun trimLocked(budget: Long) {
        val entries = root.listFiles()?.filter { it.isFile } ?: return
        var size = 0L
        for (file in entries) {
            if (file.extension == "partial" && file.name !in leases && file.delete()) continue
            size += file.length()
        }
        if (size <= budget) return
        for ((file, _) in entries.map { it to it.lastModified() }.sortedBy { it.second }) {
            if (size <= budget) break
            if (file.name in leases) continue
            val length = file.length()
            if (file.delete()) size -= length
        }
    }
    companion object {
        suspend fun valid(file: File, metadata: CloudFile): Boolean =
            file.isFile && file.length() == metadata.size && metadata.sha256 != null && digest(file) == metadata.sha256
        suspend fun digest(file: File): String = withContext(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val bytes = ByteArray(256 * 1024)
                while (true) { currentCoroutineContext().ensureActive(); val n = input.read(bytes); if (n < 0) break; digest.update(bytes, 0, n) }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
