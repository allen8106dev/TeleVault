package com.allen.televault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.people.FaceEngine
import com.allen.televault.data.people.FaceModelStore
import com.allen.televault.domain.people.FaceMath
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking

/** Uses upstream test fixtures only, never the user's photos or Telegram account. */
class FaceEngineAndroidSmokeTest {
    @Test fun actualAndroidRuntimeDetectsAndRecognizesTheSampleAcrossScale() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.context
        assumeTrue("Use -PisolatedDeviceTests=true after fetching verified fixtures.",
            context.assets.list("").orEmpty().contains("sample.jpg"))
        val directory = File(instrumentation.targetContext.cacheDir, "inference-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val models = listOf(FaceModelStore.DETECTOR, FaceModelStore.RECOGNIZER).map { model ->
                File(directory, model.name).also { file ->
                    context.assets.open(model.name).use { input -> file.outputStream().use { input.copyTo(it) } }
                    assertEquals(model.bytes, file.length())
                    val digest = MessageDigest.getInstance("SHA-256")
                    file.inputStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
                    }
                    assertEquals(model.sha256, digest.digest().joinToString("") { "%02x".format(it) })
                }
            }
            val original = context.assets.open("sample.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) }
            val smaller = Bitmap.createScaledBitmap(original, original.width / 2, original.height / 2, true)
            try {
                FaceEngine(models[0], models[1]).use { engine ->
                    suspend fun features(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).let { pixels ->
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        engine.features(pixels, bitmap.width, bitmap.height)
                    }
                    val a = features(original); val b = features(smaller)
                    assertTrue(a.isNotEmpty()); assertTrue(b.isNotEmpty())
                    assertTrue(FaceMath.cosine(a.first().second, b.first().second) > FaceMath.MATCH_THRESHOLD)
                }
            } finally { original.recycle(); smaller.recycle() }
        } finally {
            directory.listFiles().orEmpty().forEach { it.delete() }
            directory.delete()
        }
    }
}
