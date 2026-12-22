package com.allen.televault.data.people

import ai.onnxruntime.*
import com.allen.televault.domain.people.*
import com.allen.televault.core.common.InteractiveWorkBudget
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.*

/** CPU only, one image at a time. Never receives account/session data or sends image bytes. */
internal class FaceEngine(detectorFile: File, recognizerFile: File) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1); setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) }
    private val detector = try { environment.createSession(detectorFile.path, options) } catch (error: Throwable) { options.close(); throw error }
    private val recognizer = try { environment.createSession(recognizerFile.path, options) } catch (error: Throwable) { detector.close(); options.close(); throw error }
    private val detectorInput = FloatArray(3 * 640 * 640)
    private val recognizerInput = FloatArray(3 * 112 * 112)
    private val inferenceGate = Mutex()

    suspend fun features(pixels: IntArray, width: Int, height: Int): List<Pair<FaceBox, FloatArray>> = inferenceGate.withLock {
        require(width in 1..2048 && height in 1..2048 && pixels.size == width * height)
        val scale = min(640f / width, 640f / height)
        val w = (width * scale).roundToInt().coerceIn(1, 640); val h = (height * scale).roundToInt().coerceIn(1, 640)
        val input = detectorInput.apply { fill(0f) }
        for (y in 0 until h) {
            if (y % 16 == 0) checkpoint()
            for (x in 0 until w) for (c in 0..2) {
                input[c * 640 * 640 + y * 640 + x] = FaceMath.sample(pixels, width, height, x / scale, y / scale, c * 8)
            }
        }
        checkpoint()
        val boxes = OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, 640, 640)).use { tensor ->
            detector.run(mapOf(detector.inputNames.single() to tensor)).use { result ->
                fun floats(name: String): FloatArray {
                    val buffer = requireNotNull((result.get(name).orElseThrow { IllegalStateException("Recognition model output is incompatible.") } as OnnxTensor).floatBuffer)
                    return FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
                val candidates = mutableListOf<FaceBox>()
                for (stride in listOf(8, 16, 32)) {
                    val cls = floats("cls_$stride"); val obj = floats("obj_$stride"); val bbox = floats("bbox_$stride"); val kps = floats("kps_$stride")
                    val cols = 640 / stride
                    for (i in cls.indices) {
                        val score = sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                        if (score < .9f) continue
                        val cx = (i % cols + bbox[i * 4]) * stride; val cy = (i / cols + bbox[i * 4 + 1]) * stride
                        val bw = exp(bbox[i * 4 + 2]) * stride; val bh = exp(bbox[i * 4 + 3]) * stride
                        if (!bw.isFinite() || !bh.isFinite() || bw < 20 || bh < 20 || cx !in 0f..w.toFloat() || cy !in 0f..h.toFloat()) continue
                        val landmarks = FloatArray(10) { n -> (kps[i * 10 + n] + if (n % 2 == 0) i % cols else i / cols) * stride / scale }
                        if (landmarks.any { !it.isFinite() }) continue
                        candidates += FaceBox((cx - bw / 2) / scale, (cy - bh / 2) / scale, bw / scale, bh / scale, score, landmarks)
                    }
                }
                FaceMath.suppress(candidates)
            }
        }
        boxes.mapNotNull { box ->
            checkpoint()
            val transform = runCatching { FaceMath.alignment(box.landmarks) }.getOrNull() ?: return@mapNotNull null
            val crop = recognizerInput
            for (y in 0 until 112) {
                if (y % 16 == 0) checkpoint()
                for (x in 0 until 112) {
                    val sx = transform[0] * x + transform[1] * y + transform[2]
                    val sy = transform[3] * x + transform[4] * y + transform[5]
                    for (c in 0..2) crop[c * 112 * 112 + y * 112 + x] = FaceMath.sample(pixels, width, height, sx, sy, (2 - c) * 8)
                }
            }
            checkpoint()
            val vector = OnnxTensor.createTensor(environment, FloatBuffer.wrap(crop), longArrayOf(1, 3, 112, 112)).use { tensor ->
                recognizer.run(mapOf(recognizer.inputNames.single() to tensor)).use { result ->
                    val buffer = requireNotNull((result[0] as OnnxTensor).floatBuffer)
                    FaceMath.normalized(FloatArray(buffer.remaining()).also { buffer.get(it) })
                }
            }
            box to vector
        }
    }

    private suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        InteractiveWorkBudget.shared.awaitIdle()
    }

    override fun close() { recognizer.close(); detector.close(); options.close() }
}
