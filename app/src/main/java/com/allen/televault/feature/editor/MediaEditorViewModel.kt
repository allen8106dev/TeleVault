package com.allen.televault.feature.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.allen.televault.data.media.*
import com.allen.televault.domain.media.MediaEdits
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

data class EditorState(val loading: Boolean = true, val media: PreparedEdit? = null,
    val edits: MediaEdits = MediaEdits(), val preview: Bitmap? = null, val tool: String = "Crop",
    val busy: Boolean = false, val progress: Int? = null, val error: String? = null, val saved: Boolean = false)

@HiltViewModel
class MediaEditorViewModel @Inject constructor(private val repository: MediaEditingRepository) : ViewModel() {
    private val mutable = MutableStateFlow(EditorState())
    val state = mutable.asStateFlow()
    private var started = false
    private var loading: Job? = null
    private var rendering: Job? = null
    private var saving: Job? = null
    private val history = ArrayDeque<MediaEdits>()
    fun start(source: EditSource) {
        if (started) return
        started = true
        loading = viewModelScope.launch(Dispatchers.IO) {
            var prepared: PreparedEdit? = null
            try {
                prepared = repository.prepare(source)
                ensureActive()
                mutable.update { it.copy(loading = false, media = prepared,
                    edits = MediaEdits(endMs = prepared.durationMs.takeIf { source.video })) }
                preview()
            } catch (cancelled: CancellationException) {
                prepared?.let { withContext(NonCancellable) { repository.discard(it) } }; throw cancelled
            } catch (error: Exception) { mutable.update { it.copy(loading = false, error = error.message ?: "This media cannot be edited.") } }
        }
    }
    fun change(edits: MediaEdits) {
        val current = state.value
        if (current.busy || current.edits == edits) return
        history.addLast(current.edits)
        if (history.size > 40) history.removeFirst()
        mutable.update { it.copy(edits = edits, error = null) }
        preview()
    }
    fun undo() { if (history.isNotEmpty() && !state.value.busy) { mutable.update { it.copy(edits = history.removeLast()) }; preview() } }
    fun reset() { change(MediaEdits(endMs = state.value.media?.durationMs?.takeIf { it > 0 })) }
    fun tool(value: String) { mutable.update { it.copy(tool = value) }; preview() }
    private fun preview() {
        rendering?.cancel()
        val current = state.value
        val media = current.media ?: return
        rendering = viewModelScope.launch(Dispatchers.IO) {
            delay(50)
            var frame: Bitmap? = null
            try {
                if (media.source.video && current.edits.startMs > 0) frame = repository.previewFrame(media, current.edits.startMs)
                ensureActive()
                val rendered = PhotoEditRenderer.render(frame ?: media.preview, if (current.tool == "Crop")
                    current.edits.copy(crop = com.allen.televault.domain.media.MediaCrop()) else current.edits)
                if (!isActive) { rendered.recycle(); return@launch }
                // Published bitmaps remain immutable; Compose may still be drawing the previous frame.
                mutable.update { it.copy(preview = rendered) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { it.copy(error = "Preview unavailable. Try another frame or reset the edits.") } }
            finally { frame?.recycle() }
        }
    }
    fun save(uri: Uri) {
        val current = state.value; val media = current.media ?: return
        if (current.busy) return
        mutable.update { it.copy(busy = true, progress = null, error = null) }
        saving = viewModelScope.launch {
            try {
                repository.save(media, current.edits, uri) { progress -> mutable.update { it.copy(progress = progress) } }
                mutable.update { it.copy(busy = false, saved = true) }
            } catch (cancelled: CancellationException) {
                mutable.update { it.copy(busy = false, error = "Saving cancelled.") }; throw cancelled
            } catch (error: Exception) {
                mutable.update { it.copy(busy = false, error = error.message ?: "Could not save the edited copy.") }
            }
        }
    }
    fun cancelSave() { saving?.cancel() }
    override fun onCleared() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            loading?.cancelAndJoin(); rendering?.cancelAndJoin(); saving?.cancelAndJoin()
            state.value.media?.let { repository.discard(it) }
        }
    }
}
