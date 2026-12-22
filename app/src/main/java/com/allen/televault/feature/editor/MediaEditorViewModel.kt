package com.allen.televault.feature.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.allen.televault.data.media.*
import com.allen.televault.domain.media.MediaEdits
import com.allen.televault.domain.media.EditHistory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

data class EditorState(val loading: Boolean = true, val media: PreparedEdit? = null,
    val edits: MediaEdits = MediaEdits(), val preview: Bitmap? = null, val tool: String = "Crop",
    val canUndo: Boolean = false, val canRedo: Boolean = false,
    val busy: Boolean = false, val progress: Int? = null, val error: String? = null, val saved: Boolean = false)

@HiltViewModel
class MediaEditorViewModel @Inject constructor(private val repository: MediaEditingRepository) : ViewModel() {
    private val mutable = MutableStateFlow(EditorState())
    val state = mutable.asStateFlow()
    private var started = false
    private var loading: Job? = null
    private var rendering: Job? = null
    private var saving: Job? = null
    private val history = EditHistory()
    private var requestedFrame = 0L
    fun start(source: EditSource) {
        if (started) return
        started = true
        loading = viewModelScope.launch(Dispatchers.IO) {
            var prepared: PreparedEdit? = null
            try {
                prepared = repository.prepare(source)
                ensureActive()
                mutable.update { it.copy(loading = false, media = prepared, preview = prepared.preview,
                    edits = MediaEdits(endMs = prepared.durationMs.takeIf { source.video })) }
            } catch (cancelled: CancellationException) {
                prepared?.let { withContext(NonCancellable) { repository.discard(it) } }; throw cancelled
            } catch (error: Exception) { mutable.update { it.copy(loading = false, error = error.message ?: "This media cannot be edited.") } }
        }
    }
    fun change(edits: MediaEdits, continuous: Boolean = false) {
        val current = state.value
        if (current.busy || current.edits == edits) return
        history.record(current.edits, continuous)
        applyEdits(edits)
    }
    fun finishGesture() = history.finishGesture()
    fun undo() { if (!state.value.busy) history.undo(state.value.edits)?.let(::applyEdits) }
    fun redo() { if (!state.value.busy) history.redo(state.value.edits)?.let(::applyEdits) }
    fun reset() { change(MediaEdits(endMs = state.value.media?.durationMs?.takeIf { it > 0 })) }
    fun tool(value: String) {
        finishGesture()
        mutable.update { it.copy(tool = value) }
        refreshVideoFrame()
    }
    private fun applyEdits(edits: MediaEdits) {
        mutable.update { it.copy(edits = edits, error = null, canUndo = history.canUndo, canRedo = history.canRedo) }
        refreshVideoFrame()
    }
    // Photo edits are drawn directly on the prepared bitmap. Only a changed trim point
    // requires decoding another video frame for the crop tool.
    private fun refreshVideoFrame() {
        val current = state.value
        val media = current.media ?: return
        if (!media.source.video || current.tool != "Crop" || requestedFrame == current.edits.startMs) return
        val start = current.edits.startMs
        requestedFrame = start
        rendering?.cancel()
        if (start == 0L) {
            mutable.update { it.copy(preview = media.preview) }
            return
        }
        rendering = viewModelScope.launch {
            try {
                val frame = withContext(Dispatchers.IO) { repository.previewFrame(media, start) }
                ensureActive()
                mutable.update { it.copy(preview = frame) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                requestedFrame = -1L
                mutable.update { it.copy(error = "Preview unavailable. Try another frame or reset the edits.") }
            }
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
