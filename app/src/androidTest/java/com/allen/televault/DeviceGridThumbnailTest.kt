package com.allen.televault

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.allen.televault.data.local.DeviceGridThumbnail
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.feature.photos.GalleryItem
import com.allen.televault.feature.photos.previewRequest
import com.allen.televault.feature.photos.cachedPreview
import com.allen.televault.feature.photos.displayRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DeviceGridThumbnailTest {
    @Test fun systemThumbnailLoadsThroughProductionCoilComponentsAndUsesMemoryCache() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("Use the isolated package to protect the installed vault.",
            context.packageName.endsWith(".devicecheck"))
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "televault-thumbnail-test-${System.nanoTime()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.BLUE)
            checkNotNull(resolver.openOutputStream(uri)).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val photo = DevicePhoto(uri.toString(), "test.jpg", "image/jpeg", 1, modifiedAt = 1)
            val loader = SingletonImageLoader.get(context)
            val request = ImageRequest.Builder(context).data(DeviceGridThumbnail(photo)).size(128).build()
            val first = loader.execute(request)
            assertTrue(first is SuccessResult)
            first as SuccessResult
            assertTrue(first.image.width in 1..512)
            assertTrue(first.image.height in 1..512)
            val second = loader.execute(request)
            assertTrue(second is SuccessResult)
            assertEquals(coil3.decode.DataSource.MEMORY_CACHE, (second as SuccessResult).dataSource)
            // Grid cache entries must be separate from full-size viewer requests and edits.
            val keys = DeviceGridThumbnail.CacheKey()
            val options = coil3.request.Options(context)
            assertNotEquals(uri.toString(), keys.key(DeviceGridThumbnail(photo), options))
            assertNotEquals(keys.key(DeviceGridThumbnail(photo), options),
                keys.key(DeviceGridThumbnail(photo.copy(modifiedAt = 2)), options))
            val item = GalleryItem(photo.uri, photo.name, photo.uri, 1, false, "On device",
                devicePhoto = photo, deviceUri = photo.uri)
            val tile = loader.execute(item.previewRequest(context, photo.uri)) as SuccessResult
            assertSame((tile.image as coil3.BitmapImage).bitmap, item.cachedPreview(loader))
            val opening = loader.execute(item.previewRequest(context, photo.uri)) as SuccessResult
            assertEquals(coil3.decode.DataSource.MEMORY_CACHE, opening.dataSource)
            val display = loader.execute(item.displayRequest(context, photo.uri, 960)) as SuccessResult
            assertNotEquals(tile.memoryCacheKey, display.memoryCacheKey)
            assertTrue(display.image.width > tile.image.width)
            val reopened = loader.execute(item.displayRequest(context, photo.uri, 960)) as SuccessResult
            assertEquals(coil3.decode.DataSource.MEMORY_CACHE, reopened.dataSource)
            val modified = item.copy(devicePhoto = photo.copy(generationModified = 99))
            assertNull(modified.cachedPreview(loader))
            val fresh = loader.execute(modified.displayRequest(context, photo.uri, 960)) as SuccessResult
            assertNotEquals(display.memoryCacheKey, fresh.memoryCacheKey)
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
