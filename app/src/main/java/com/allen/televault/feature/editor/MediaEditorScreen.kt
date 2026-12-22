package com.allen.televault.feature.editor

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.allen.televault.data.media.PhotoEditRenderer
import com.allen.televault.data.media.PreparedEdit
import com.allen.televault.domain.media.*
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun MediaEditorScreen(state: EditorState, model: MediaEditorViewModel, onClose: () -> Unit, onSaved: () -> Unit) {
    var confirmClose by remember { mutableStateOf(false) }
    if (state.saved) {
        LaunchedEffect(Unit) { onSaved() }
        Box(Modifier.fillMaxSize())
        return
    }
    val media = state.media
    val mime = if (media?.source?.video == true) "video/mp4" else if (media?.alpha == true) "image/png" else "image/jpeg"
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri -> uri?.let(model::save) }
    val changed = state.edits != MediaEdits(endMs = media?.durationMs?.takeIf { it > 0 })
    fun close() { if (state.busy || changed) confirmClose = true else onClose() }
    BackHandler { close() }
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::close) { Icon(Icons.Default.Close, "Close editor") }
                IconButton(onClick = model::undo, enabled = !state.busy && state.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                IconButton(onClick = model::redo, enabled = !state.busy && state.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                IconButton(onClick = model::reset, enabled = !state.busy && changed) { Icon(Icons.Default.RestartAlt, "Reset") }
                Spacer(Modifier.weight(1f))
                Button(enabled = !state.loading && !state.busy && state.preview != null, onClick = {
                    val base = media?.source?.name?.substringBeforeLast('.')?.take(100).orEmpty().ifBlank { "Media" }
                    save.launch("${base}_edited.${if (mime == "video/mp4") "mp4" else if (mime == "image/png") "png" else "jpg"}")
                }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Save copy", maxLines = 1) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val maxTools = minOf(206.dp, maxHeight * .54f)
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(1f).padding(10.dp), contentAlignment = Alignment.Center) {
                        val preview = state.preview
                        if (media?.source?.video == true && state.tool != "Crop" && !state.busy) {
                            VideoEditPreview(media, state.edits)
                        } else if (preview != null && media != null) {
                            EditPreview(preview, state.edits, state.tool == "Crop" && !state.busy, !media.source.video,
                                onFinish = model::finishGesture) { model.change(state.edits.copy(crop = it), continuous = true) }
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
                        Surface(Modifier.fillMaxWidth().height(maxTools), color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
                            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Box(Modifier.fillMaxWidth().heightIn(min = 118.dp), contentAlignment = Alignment.Center) {
                                    EditorControls(state, media, model)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val tools = listOf("Crop" to Icons.Default.Crop, "Filters" to Icons.Default.FilterVintage,
                                        "Adjust" to Icons.Default.Tune) + if (media.source.video) listOf("Video" to Icons.Default.ContentCut) else emptyList()
                                    tools.forEach { (tool, icon) ->
                                        val active = state.tool == tool
                                        val color = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                        Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                                            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                            .semantics { selected = active }.clickable(role = Role.Tab) { model.tool(tool) }
                                            .padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(icon, null, tint = color)
                                            Text(tool, color = color, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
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

@Composable
internal fun EditPreview(preview: Bitmap, edits: MediaEdits, cropping: Boolean, allowCompare: Boolean,
    onFinish: () -> Unit, onCrop: (MediaCrop) -> Unit) {
    var compare by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().semantics { contentDescription = "Edit preview" }
        .pointerInput(allowCompare) {
            if (!allowCompare) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (awaitLongPressOrCancellation(down.id) != null) {
                    compare = true
                    try { waitForUpOrCancellation() } finally { compare = false }
                }
            }
        }) {
        val visible = when {
            compare -> MediaEdits()
            cropping -> edits.copy(crop = MediaCrop())
            else -> edits
        }
        PreviewCanvas(preview, visible, Modifier.fillMaxSize())
        if (compare) {
            Text("Original", Modifier.align(Alignment.TopCenter).background(Color.Black.copy(.75f), RoundedCornerShape(24.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp), color = Color.White)
        } else if (cropping) {
            val (w, h) = visible.outputSize(preview.width, preview.height)
            CropOverlay(w, h, edits.crop, onFinish, onCrop)
        }
    }
}

@Composable
private fun PreviewCanvas(bitmap: Bitmap, edits: MediaEdits, modifier: Modifier) {
    val paint = remember(edits.filter, edits.brightness, edits.contrast, edits.saturation) { PhotoEditRenderer.paint(edits) }
    Canvas(modifier) {
        drawIntoCanvas { PhotoEditRenderer.draw(it.nativeCanvas, bitmap, edits, size.width, size.height, paint) }
    }
}

@Composable
private fun EditorControls(state: EditorState, media: PreparedEdit, model: MediaEditorViewModel) {
    val edits = state.edits
    val scroll = Modifier.horizontalScroll(rememberScrollState())
    when (state.tool) {
        "Crop" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { model.change(edits.rotate()) }) { Icon(Icons.AutoMirrored.Filled.RotateRight, "Rotate clockwise") }
                IconToggleButton(checked = edits.flip, onCheckedChange = { model.change(edits.copy(flip = it, crop = MediaCrop())) }) {
                    Icon(Icons.Default.Flip, "Flip horizontally")
                }
                TextButton(onClick = { model.change(edits.copy(crop = MediaCrop())) }) { Text("Full") }
            }
            Row(scroll, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val w = if (edits.turns % 2 == 0) media.width else media.height
                val h = if (edits.turns % 2 == 0) media.height else media.width
                listOf("1:1" to 1f, "4:3" to 4f / 3, "16:9" to 16f / 9, "9:16" to 9f / 16).forEach { (label, ratio) ->
                    val crop = MediaCrop.centered(w, h, ratio)
                    FilterChip(selected = edits.crop == crop, onClick = { model.change(edits.copy(crop = crop)) }, label = { Text(label) })
                }
            }
        }
        "Filters" -> Row(scroll, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MediaFilter.entries.forEach { filter ->
                val active = edits.filter == filter
                val shape = RoundedCornerShape(12.dp)
                Column(Modifier.clip(shape).semantics { selected = active }.clickable(role = Role.Button) {
                    model.change(edits.copy(filter = filter))
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                    PreviewCanvas(media.preview, edits.copy(filter = filter), Modifier.size(68.dp).clip(shape)
                        .background(Color.Black).border(2.dp, if (active) MaterialTheme.colorScheme.primary else Color.Transparent, shape))
                    Text(filter.name, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        "Adjust" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            var choice by rememberSaveable { mutableIntStateOf(0) }
            val labels = listOf("Brightness", "Contrast", "Saturation")
            val value = when (choice) { 0 -> edits.brightness * 2; 1 -> edits.contrast * 2; else -> edits.saturation - 1 }
            Row(scroll, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.forEachIndexed { i, label ->
                    FilterChip(selected = choice == i, onClick = { model.finishGesture(); choice = i }, label = { Text(label) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Slider(value = value, valueRange = -1f..1f, modifier = Modifier.weight(1f).semantics { contentDescription = labels[choice] },
                    onValueChangeFinished = model::finishGesture, onValueChange = { v ->
                        model.change(when (choice) {
                            0 -> edits.copy(brightness = v / 2)
                            1 -> edits.copy(contrast = v / 2)
                            else -> edits.copy(saturation = v + 1)
                        }, continuous = true)
                    })
                Text((value * 100).roundToInt().toString(), Modifier.padding(start = 10.dp).width(36.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        "Video" -> Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Trim · ${seconds(edits.startMs)} – ${seconds(edits.endMs ?: media.durationMs)}", Modifier.weight(1f))
                Text("Mute", Modifier.padding(end = 8.dp))
                Switch(checked = edits.muted, onCheckedChange = { model.change(edits.copy(muted = it)) })
            }
            RangeSlider(value = edits.startMs.toFloat()..(edits.endMs ?: media.durationMs).toFloat(),
                valueRange = 0f..media.durationMs.toFloat(), onValueChangeFinished = model::finishGesture, onValueChange = { range ->
                    val start = range.start.toLong().coerceIn(0, media.durationMs - 1)
                    val end = range.endInclusive.toLong().coerceIn(start + 1, media.durationMs)
                    model.change(edits.copy(startMs = start, endMs = end), continuous = true)
                })
        }
    }
}

private fun seconds(ms: Long) = String.format(Locale.getDefault(), "%.1fs", ms / 1000.0)

@Composable
private fun CropOverlay(width: Int, height: Int, crop: MediaCrop, onFinish: () -> Unit, onChange: (MediaCrop) -> Unit) {
    val current by rememberUpdatedState(crop)
    val update by rememberUpdatedState(onChange)
    Canvas(Modifier.fillMaxSize().pointerInput(width, height) {
        val scale = minOf(size.width.toFloat() / width, size.height.toFloat() / height)
        val w = width * scale; val h = height * scale
        val left = (size.width - w) / 2; val top = (size.height - h) / 2
        var start = current; var origin = Offset.Zero; var corner = -1
        detectDragGestures(onDragEnd = onFinish, onDragCancel = onFinish, onDragStart = { point ->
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
