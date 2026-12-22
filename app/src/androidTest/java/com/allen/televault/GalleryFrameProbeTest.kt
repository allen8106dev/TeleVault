package com.allen.televault

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import coil3.compose.AsyncImage
import com.allen.televault.feature.photos.PhotosTimelineGrid
import com.allen.televault.feature.photos.photoTileTransition
import kotlinx.coroutines.delay
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real-clock diagnostic, not a release benchmark. Fixtures never enter the user's library. */
class GalleryFrameProbeTest {
    @Test fun productionGridScrollsWithDecodedImagesAndReportsFrameTimes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue("Run with -PisolatedDeviceTests=true", context.packageName.endsWith(".devicecheck"))
        val directory = File(context.cacheDir, "frame-probe-${System.nanoTime()}").apply { mkdirs() }
        val fixtures = (0 until 48).map { index ->
            File(directory, "$index.jpg").also { target ->
                val bitmap = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
                bitmap.setPixels(IntArray(384 * 384) { pixel ->
                    android.graphics.Color.rgb((pixel % 384 + index * 17) % 256,
                        (pixel / 384 + index * 11) % 256, (pixel % 97 + index * 23) % 256)
                }, 0, 384, 0, 0, 384, 384)
                target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                bitmap.recycle()
            }
        }
        val durations = Collections.synchronizedList(mutableListOf<Long>())
        val recording = AtomicBoolean(false)
        val decoded = AtomicInteger()
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val metricsThread = HandlerThread("GalleryFrameProbe").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            if (recording.get() && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L)
                durations.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION))
        }
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.addOnFrameMetricsAvailableListener(listener, Handler(metricsThread.looper))
                    activity.setContent {
                        val state = rememberLazyGridState()
                        MaterialTheme {
                            PhotosTimelineGrid(state, GridCells.Fixed(3), Modifier.fillMaxSize()) {
                                items(2_000, key = { it }, contentType = { "media" }) { index ->
                                    AsyncImage(fixtures[index % fixtures.size], null,
                                        modifier = photoTileTransition(3, 1f), contentScale = ContentScale.Crop,
                                        onSuccess = { decoded.incrementAndGet() })
                                }
                            }
                        }
                        LaunchedEffect(Unit) {
                            try {
                                delay(2_000) // Separate startup and initial image loads from the scrolling sample.
                                recording.set(true)
                                repeat(8) { pass ->
                                    state.animateScrollBy(if (pass < 4) 1_400f else -1_400f, tween(450))
                                    delay(200)
                                }
                            } catch (error: Throwable) { failure.set(error) }
                            finally { recording.set(false); done.countDown() }
                        }
                    }
                }
                assertTrue("Scrolling did not finish", done.await(45, TimeUnit.SECONDS))
                scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
            }
            failure.get()?.let { throw AssertionError("Scrolling failed", it) }
            val frames = synchronized(durations) { durations.sorted() }
            assertTrue("No frame metrics were delivered", frames.size >= 20)
            assertTrue("Image decoding did not succeed", decoded.get() > 0)
            fun percentile(percent: Int) = frames[((frames.size - 1) * percent / 100)].toDouble() / 1_000_000
            instrumentation.sendStatus(0, Bundle().apply {
                putString("stream", "GalleryFrameProbe: frames=${frames.size}, decoded=${decoded.get()}, " +
                    "p50Ms=${percentile(50)}, p90Ms=${percentile(90)}, p95Ms=${percentile(95)}, " +
                    "over16_67ms=${frames.count { it > 16_666_667 }}, over33_33ms=${frames.count { it > 33_333_333 }}\n")
            })
        } finally {
            metricsThread.quitSafely()
            directory.deleteRecursively() // Only this test's private, freshly-created fixture directory.
        }
    }
}
