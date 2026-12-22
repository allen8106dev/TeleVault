package com.allen.televault.feature.photos

import com.allen.televault.data.local.CloudFileEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Thumbnail request windows and retry state shared by Photos, albums, and Bin covers. */
class PhotosThumbnailState(
    private val scope: CoroutineScope,
    private val loadThumbnail: suspend (CloudFileEntity, Boolean) -> java.io.File?,
    private val describeError: (Throwable) -> String,
) {
    data class UiState(val path: String? = null, val error: String? = null)

    private val states = mutableMapOf<String, MutableStateFlow<UiState>>()
    private val jobs = mutableMapOf<String, Job>()
    private val windows = mutableMapOf<String, Pair<List<CloudFileEntity>, Set<String>>>()
    // A missing native preview must not be fetched again every time another row moves.
    // Keep misses only while requested and allow one promotion when a tile becomes visible.
    private val misses = mutableMapOf<String, Boolean>()

    fun state(key: String): MutableStateFlow<UiState> = synchronized(states) {
        states.getOrPut(key) { MutableStateFlow(UiState()) }
    }

    fun window(files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) = window("photos", files, visibleKeys)

    fun window(consumer: String, files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) {
        val previousKeys = windows.values.flatMap { it.first }.map { it.key }.toSet()
        if (files.isEmpty()) windows.remove(consumer)
        else windows[consumer] = files.distinctBy { it.key } to visibleKeys
        val wanted = windows.values.flatMap { it.first }.associateBy { it.key }
        val visible = windows.values.flatMap { it.second }.toSet()
        misses.keys.retainAll(wanted.keys)
        jobs.keys.filter { it !in wanted }.forEach { key -> jobs.remove(key)?.cancel() }
        // Composed/prefetched tiles can still hold these flows after leaving the request
        // window. Replacing them strands those tiles on a flow that never receives results.
        // Keep the lightweight flow identities until the account/destination is reset.
        synchronized(states) {
            (previousKeys - wanted.keys).forEach { key ->
                states[key]?.let { flow ->
                    if (flow.subscriptionCount.value == 0) flow.value = UiState()
                }
            }
        }
        // Visible requests take the available loader slots before speculative neighbors.
        wanted.entries.sortedByDescending { it.key in visible }.forEach { (key, file) ->
            val allowFallback = key in visible
            if (misses[key] == true || (!allowFallback && key in misses)) return@forEach
            val current = state(key).value
            // Re-entering a window revalidates the disk cache off the UI thread: an older
            // retained flow may reference a thumbnail evicted by the bounded file cache.
            if ((current.path != null && key in previousKeys) || key in jobs || current.error != null) return@forEach
            queue(file, allowFallback)
        }
    }

    private fun queue(file: CloudFileEntity, allowFallback: Boolean) {
        val key = file.key
        val target = state(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var promote = false
            try {
                val path = loadThumbnail(file, allowFallback)
                currentCoroutineContext().ensureActive()
                if (path != null) {
                    misses.remove(key)
                    target.value = UiState(path = path.path)
                }
                else {
                    misses[key] = allowFallback
                    target.value = UiState()
                    promote = !allowFallback
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                target.value = UiState(error = describeError(error))
            } finally {
                if (jobs[key] == currentCoroutineContext()[Job]) {
                    jobs.remove(key)
                    // A preload may have become visible during retrieval. Finish the native
                    // thumbnail first; only retry with full fallback if it produced no preview.
                    if (promote && windows.values.any { key in it.second }) queue(file, true)
                }
            }
        }
        jobs[key] = job
        job.start()
    }

    fun retry(file: CloudFileEntity) {
        misses.remove(file.key)
        state(file.key).value = UiState()
        jobs.remove(file.key)?.cancel()
        queue(file, allowFallback = true)
    }

    fun cancelAndReset() {
        misses.clear()
        jobs.values.forEach(Job::cancel)
        jobs.clear()
        synchronized(states) {
            states.values.forEach { it.value = UiState() }
            states.clear()
        }
        windows.clear()
    }
}
