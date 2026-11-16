package com.allen.televault.feature.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.allen.televault.domain.media.*
import java.util.Locale

@Composable
internal fun MediaEditorScreen(state: EditorState, model: MediaEditorViewModel, onClose: () -> Unit, onSaved: () -> Unit) {
    var confirmClose by remember { mutableStateOf(false) }
    // Remove the editor/player from composition before finishing the Activity.
    // Do not recreate a video preview for the brief saved -> finish transition.
    if (state.saved) {
        LaunchedEffect(Unit) { onSaved() }
        Box(Modifier.fillMaxSize())
        return
    }
    val media = state.media
    val mime = if (media?.source?.video == true) "video/mp4" else if (media?.alpha == true) "image/png" else "image/jpeg"
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri -> uri?.let(model::save) }
    fun close() { if (state.busy || state.edits != MediaEdits(endMs = media?.durationMs?.takeIf { it > 0 })) confirmClose = true else onClose() }
    BackHandler { close() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::close) { Icon(Icons.Default.Close, "Close editor") }
                Text("Edit", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = model::undo, enabled = !state.busy && media != null) { Icon(Icons.Default.Undo, "Undo") }
                TextButton(onClick = model::reset, enabled = !state.busy && media != null) { Text("Reset") }
                Button(enabled = !state.loading && !state.busy && state.preview != null, onClick = {
                    val base = media?.source?.name?.substringBeforeLast('.')?.take(100).orEmpty().ifBlank { "Media" }
                    save.launch("${base}_edited.${if (mime == "video/mp4") "mp4" else if (mime == "image/png") "png" else "jpg"}")
                }) { Text("Save copy") }
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(12.dp), contentAlignment = Alignment.Center) {
                val preview = state.preview
                if (media?.source?.video == true && state.tool != "Crop" && !state.busy) {
                    VideoEditPreview(media, state.edits)
                } else if (preview != null) {
                    Image(preview.asImageBitmap(), "Edit preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    if (state.tool == "Crop" && !state.busy) CropOverlay(preview.width, preview.height, state.edits.crop) {
                        model.change(state.edits.copy(crop = it))
                    }
                } else if (state.loading) CircularProgressIndicator()
            }
            state.error?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            if (state.busy) {
                if (state.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(state.progress?.let { "Saving copy · $it%" } ?: "Saving copy")
                    TextButton(onClick = model::cancelSave) { Text("Cancel") }
                }
            } else if (media != null) {
                Column(Modifier.fillMaxWidth().heightIn(max = 300.dp)
                    .verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()).padding(horizontal = 16.dp)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (listOf("Crop", "Filters", "Adjust") + if (media.source.video) listOf("Video") else emptyList()).forEach { tool ->
                            FilterChip(selected = state.tool == tool, onClick = { model.tool(tool) }, label = { Text(tool) })
                        }
                    }
                    when (state.tool) {
                        "Crop" -> {
                            Row(Modifier.horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { model.change(state.edits.rotate()) }) { Icon(Icons.Default.RotateRight, "Rotate clockwise") }
                                IconButton(onClick = { model.change(state.edits.copy(flip = !state.edits.flip, crop = MediaCrop())) }) { Icon(Icons.Default.Flip, "Flip horizontally") }
                                TextButton(onClick = { model.change(state.edits.copy(crop = MediaCrop())) }) { Text("Full") }
                                listOf("1:1" to 1f, "4:3" to 4f / 3, "16:9" to 16f / 9, "9:16" to 9f / 16).forEach { (label, ratio) ->
                                    TextButton(onClick = {
                                        val w = if (state.edits.turns % 2 == 0) media.width else media.height
                                        val h = if (state.edits.turns % 2 == 0) media.height else media.width
                                        model.change(state.edits.copy(crop = MediaCrop.centered(w, h, ratio)))
                                    }) { Text(label) }
                                }
                            }
                        }
                        "Filters" -> Row(Modifier.horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MediaFilter.entries.forEach { filter -> FilterChip(selected = state.edits.filter == filter,
                                onClick = { model.change(state.edits.copy(filter = filter)) }, label = { Text(filter.name) }) }
                        }
                        "Adjust" -> {
                            Adjustment("Brightness", state.edits.brightness, -.5f.. .5f) { model.change(state.edits.copy(brightness = it)) }
                            Adjustment("Contrast", state.edits.contrast, -.5f.. .5f) { model.change(state.edits.copy(contrast = it)) }
                            Adjustment("Saturation", state.edits.saturation, 0f..2f) { model.change(state.edits.copy(saturation = it)) }
                        }
                        "Video" -> {
                            Text("Trim · ${seconds(state.edits.startMs)} – ${seconds(state.edits.endMs ?: media.durationMs)}")
                            RangeSlider(value = state.edits.startMs.toFloat()..(state.edits.endMs ?: media.durationMs).toFloat(),
                                valueRange = 0f..media.durationMs.toFloat(), onValueChange = { range ->
                                    val start = range.start.toLong().coerceIn(0, media.durationMs - 1)
                                    val end = range.endInclusive.toLong().coerceIn(start + 1, media.durationMs)
                                    model.change(state.edits.copy(startMs = start, endMs = end))
                                })
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Mute audio", Modifier.weight(1f)); Switch(checked = state.edits.muted,
                                    onCheckedChange = { model.change(state.edits.copy(muted = it)) })
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmClose) AlertDialog(onDismissRequest = { confirmClose = false }, title = { Text(if (state.busy) "Cancel saving?" else "Discard edits?") },
        confirmButton = { TextButton(onClick = { model.cancelSave(); onClose() }) { Text(if (state.busy) "Cancel and close" else "Discard") } },
        dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Keep editing") } })
}

private fun seconds(ms: Long) = String.format(Locale.getDefault(), "%.1fs", ms / 1000.0)

@Composable
private fun Adjustment(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Slider(value = value, onValueChange = onChange, valueRange = range)
}

@Composable
private fun CropOverlay(width: Int, height: Int, crop: MediaCrop, onChange: (MediaCrop) -> Unit) {
    val current by rememberUpdatedState(crop)
    val update by rememberUpdatedState(onChange)
    Canvas(Modifier.fillMaxSize().pointerInput(width, height) {
        val scale = minOf(size.width.toFloat() / width, size.height.toFloat() / height)
        val w = width * scale; val h = height * scale
        val left = (size.width - w) / 2; val top = (size.height - h) / 2
        var start = current; var origin = Offset.Zero; var corner = -1
        detectDragGestures(onDragStart = { point ->
            start = current; origin = point
            val corners = listOf(Offset(start.left, start.top), Offset(start.right, start.top), Offset(start.left, start.bottom), Offset(start.right, start.bottom))
            val p = Offset((point.x - left) / w, (point.y - top) / h)
            val closest = corners.indices.minBy { (corners[it] - p).getDistance() }
            corner = if ((Offset(left + corners[closest].x * w, top + corners[closest].y * h) - point).getDistance() < 40.dp.toPx()) closest else -1
        }, onDrag = { change, _ ->
            change.consume()
            val dx = (change.position.x - origin.x) / w; val dy = (change.position.y - origin.y) / h
            val next = if (corner < 0) {
                val x = dx.coerceIn(-start.left, 1 - start.right); val y = dy.coerceIn(-start.top, 1 - start.bottom)
                MediaCrop(start.left + x, start.top + y, start.right + x, start.bottom + y)
            } else {
                MediaCrop(if (corner % 2 == 0) (start.left + dx).coerceIn(0f, start.right - .03f) else start.left,
                    if (corner < 2) (start.top + dy).coerceIn(0f, start.bottom - .03f) else start.top,
                    if (corner % 2 == 1) (start.right + dx).coerceIn(start.left + .03f, 1f) else start.right,
                    if (corner >= 2) (start.bottom + dy).coerceIn(start.top + .03f, 1f) else start.bottom)
            }
            update(next)
        })
    }) {
        val scale = minOf(size.width / width, size.height / height)
        val w = width * scale; val h = height * scale
        val x = (size.width - w) / 2; val y = (size.height - h) / 2
        val l = x + crop.left * w; val r = x + crop.right * w; val t = y + crop.top * h; val b = y + crop.bottom * h
        drawRect(Color.Black.copy(alpha = .55f), Offset(x, y), Size(w, t - y))
        drawRect(Color.Black.copy(alpha = .55f), Offset(x, b), Size(w, y + h - b))
        drawRect(Color.Black.copy(alpha = .55f), Offset(x, t), Size(l - x, b - t))
        drawRect(Color.Black.copy(alpha = .55f), Offset(r, t), Size(x + w - r, b - t))
        drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
        for (fraction in listOf(1f / 3, 2f / 3)) {
            drawLine(Color.White.copy(alpha = .5f), Offset(l + (r - l) * fraction, t), Offset(l + (r - l) * fraction, b))
            drawLine(Color.White.copy(alpha = .5f), Offset(l, t + (b - t) * fraction), Offset(r, t + (b - t) * fraction))
        }
        listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b)).forEach { drawCircle(Color.White, 5.dp.toPx(), it) }
    }
}
