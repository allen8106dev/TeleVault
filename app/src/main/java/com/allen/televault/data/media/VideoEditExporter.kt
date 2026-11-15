package com.allen.televault.data.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.*
import com.allen.televault.domain.media.MediaEdits
import kotlinx.coroutines.*
import java.io.File

@OptIn(UnstableApi::class)
internal object VideoEditExporter {
    fun effects(edits: MediaEdits): List<Effect> {
        val cm = edits.colorMatrix()
        val rgb = floatArrayOf(cm[0], cm[5], cm[10], 0f, cm[1], cm[6], cm[11], 0f,
            cm[2], cm[7], cm[12], 0f, cm[4] / 255, cm[9] / 255, cm[14] / 255, 1f)
        return listOf(
            ScaleAndRotateTransformation.Builder().setRotationDegrees(-edits.turns * 90f).build(),
            ScaleAndRotateTransformation.Builder().setScale(if (edits.flip) -1f else 1f, 1f).build(),
            Crop(edits.crop.left * 2 - 1, edits.crop.right * 2 - 1, 1 - edits.crop.bottom * 2, 1 - edits.crop.top * 2),
            object : RgbMatrix { override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = rgb })
    }
    suspend fun export(context: Context, media: PreparedEdit, edits: MediaEdits, output: File, progress: (Int?) -> Unit) =
      withContext(Dispatchers.Main.immediate) {
        require(edits.startMs < media.durationMs && (edits.endMs ?: media.durationMs) <= media.durationMs)
        val item = MediaItem.Builder().setUri(Uri.fromFile(media.file)).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(edits.startMs)
                .setEndPositionMs(edits.endMs ?: media.durationMs).build()).build()
        val edited = EditedMediaItem.Builder(item).setRemoveAudio(edits.muted)
            .setEffects(Effects(emptyList(), effects(edits))).build()
        val done = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.complete(Unit) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(IllegalStateException("This video could not be exported on this device. Try a shorter clip or fewer effects.", exportException))
                }
            }).build()
        try {
            transformer.start(edited, output.path)
            val holder = ProgressHolder()
            while (!done.isCompleted) {
                delay(250)
                val available = transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE
                progress(if (available) holder.progress else null)
            }
            done.await()
        } finally { transformer.cancel() }
    }
}
