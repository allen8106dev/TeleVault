package com.allen.televault

import android.graphics.*
import android.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.net.toUri
import com.allen.televault.data.local.FaceSampleEntity
import com.allen.televault.data.people.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.UUID

class FacePreviewTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun isolatedInstallationOnly() { assumeTrue(context.packageName.endsWith(".devicecheck")) }

    @Test fun originalRegionRetainsDetailInsteadOfUpscalingTinyFallback() {
        val file = File(context.cacheDir,"cover-${UUID.randomUUID()}.jpg")
        val original = Bitmap.createBitmap(1536,1536,Bitmap.Config.ARGB_8888)
        val fallback = Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(original)
        for (x in 0 until 1536 step 24) canvas.drawRect(x.toFloat(),0f,(x+12).toFloat(),1536f,Paint().apply { color=Color.WHITE })
        try {
            file.outputStream().use { original.compress(Bitmap.CompressFormat.JPEG,100,it) }
            val bytes = requireNotNull(FacePreviewRenderer(context).render(file.toUri().toString(),0f,0f,.5f,.5f,fallback))
            val result = BitmapFactory.decodeByteArray(bytes,0,bytes.size)
            try {
                assertEquals(512,result.width); assertEquals(512,result.height)
                val values=(0 until result.width).map { Color.red(result.getPixel(it,result.height/2)) }
                assertTrue(values.max()-values.min()>200)
                assertFalse(fallback.isRecycled)
            } finally { result.recycle() }
        } finally { original.recycle(); fallback.recycle(); file.delete() }
    }
    @Test fun rotatedOriginalProducesTheCorrectUprightFaceRegion() {
        val file=File(context.cacheDir,"cover-${UUID.randomUUID()}.jpg")
        val original=Bitmap.createBitmap(1200,800,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(original)
        canvas.drawColor(Color.RED)
        canvas.drawRect(0f,400f,600f,800f,Paint().apply { color=Color.BLUE })
        try {
            file.outputStream().use { original.compress(Bitmap.CompressFormat.JPEG,100,it) }
            ExifInterface(file.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION,"6"); saveAttributes() }
            val bytes=requireNotNull(FacePreviewRenderer(context).render(file.toUri().toString(),0f,0f,.5f,1f/3f))
            val result=BitmapFactory.decodeByteArray(bytes,0,bytes.size)
            try { assertTrue(Color.blue(result.getPixel(result.width/2,result.height/2))>240); assertTrue(Color.red(result.getPixel(result.width/2,result.height/2))<15) }
            finally { result.recycle() }
        } finally { original.recycle(); file.delete() }
    }
    @Test fun previewsPersistEncryptedStayScopedAndForgetRemovesThem() = runBlocking {
        val account=System.nanoTime(); val chat=-777L
        val face=FaceSampleEntity(UUID.randomUUID().toString(),account,chat,"person","media",byteArrayOf(),0f,0f,.5f,.5f)
        val cipher=FaceFeatureCipher(); val store=FacePreviewStore(context,cipher)
        val bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
        val bytes=try { ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG,92,it); it.toByteArray() } } finally { bitmap.recycle() }
        try {
            store.save(face,bytes) { false }; assertNull(store.read(face))
            store.save(face,bytes) { true }
            assertArrayEquals(bytes,FacePreviewStore(context,cipher).read(face))
            assertNull(store.read(face.copy(accountId=account+1)))
            val disk=File(context.noBackupFilesDir,"people-covers").listFiles()!!.single { it.name.startsWith("${account}_${chat}_") }
            assertFalse(bytes.contentEquals(disk.readBytes()))
            val tampered=disk.readBytes(); tampered[tampered.lastIndex]=(tampered.last().toInt() xor 1).toByte(); disk.writeBytes(tampered)
            assertNull(FacePreviewStore(context,cipher).read(face))
            store.forget(account,chat); assertNull(store.read(face))
        } finally { store.forget(account,chat) }
    }
}
