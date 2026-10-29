package com.allen.televault.feature.photos

import com.allen.televault.data.local.CloudFileEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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
    private val fallbackJobs = mutableSetOf<String>()
    private val windows = mutableMapOf<String, Pair<List<CloudFileEntity>, Set<String>>>()

    fun state(key: String): MutableStateFlow<UiState> = synchronized(states) {
        states.getOrPut(key) { MutableStateFlow(UiState()) }
    }

    fun window(files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) = window("photos", files, visibleKeys)

    fun window(consumer: String, files: List<CloudFileEntity>, visibleKeys: Set<String> = emptySet()) {
        if (files.isEmpty()) windows.remove(consumer)
        else windows[consumer] = files.distinctBy { it.key } to visibleKeys
        val wanted = windows.values.flatMap { it.first }.associateBy { it.key }
        val visible = windows.values.flatMap { it.second }.toSet()
        jobs.keys.filter { it !in wanted }.forEach { key -> jobs.remove(key)?.cancel(); fallbackJobs.remove(key) }
        synchronized(states) { states.keys.retainAll(wanted.keys) }
        wanted.forEach { (key, file) ->
            val allowFallback = key in visible
            if (key in jobs && allowFallback != (key in fallbackJobs)) {
                jobs.remove(key)?.cancel()
                fallbackJobs.remove(key)
            }
            val current = state(key).value
            if (current.path != null || key in jobs || current.error != null) return@forEach
            queue(file, allowFallback)
        }
    }

    private fun queue(file: CloudFileEntity, allowFallback: Boolean) {
        val key = file.key
        if (allowFallback) fallbackJobs.add(key) else fallbackJobs.remove(key)
        val job = scope.launch {
            try {
                val path = loadThumbnail(file, allowFallback)
                if (path != null) state(key).value = UiState(path = path.path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state(key).value = UiState(error = describeError(error))
            } finally {
                if (jobs[key] == currentCoroutineContext()[Job]) {
                    jobs.remove(key)
                    fallbackJobs.remove(key)
                }
            }
        }
        jobs[key] = job
    }

    fun retry(file: CloudFileEntity) {
        state(file.key).value = UiState()
        jobs.remove(file.key)?.cancel()
        fallbackJobs.remove(file.key)
        queue(file, allowFallback = true)
    }

    fun cancelAndReset() {
        jobs.values.forEach(Job::cancel)
        jobs.clear()
        fallbackJobs.clear()
        synchronized(states) {
            states.values.forEach { it.value = UiState() }
            states.clear()
        }
        windows.clear()
    }
}
