package com.allen.televault

import com.allen.televault.data.people.FaceEngine
import com.allen.televault.data.people.FaceModelStore
import com.allen.televault.domain.people.FaceMath
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking

class FaceEngineSmokeTest {
    @Test fun pinnedModelsDetectAndRecognizeTheSameFaceAcrossImageScale() = runBlocking {
        val directory = listOf(File("build/face-models"), File("app/build/face-models")).firstOrNull { File(it,"sample.jpg").isFile }
        assumeTrue("Run python tools/fetch_face_test_models.py for the real inference smoke test.", directory != null)
        val folder = requireNotNull(directory)
        val models = listOf(FaceModelStore.DETECTOR, FaceModelStore.RECOGNIZER).map { model ->
            File(folder,model.name).also { file ->
                assertEquals(model.bytes,file.length())
                assertEquals(model.sha256,MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) })
            }
        }
        val image = ImageIO.read(File(folder,"sample.jpg"))
        val smaller = java.awt.image.BufferedImage(image.width/2,image.height/2,java.awt.image.BufferedImage.TYPE_INT_RGB)
        smaller.createGraphics().apply { drawImage(image,0,0,smaller.width,smaller.height,null); dispose() }
        FaceEngine(models[0],models[1]).use { engine ->
            val original = engine.features(image.getRGB(0,0,image.width,image.height,null,0,image.width),image.width,image.height)
            val scaled = engine.features(smaller.getRGB(0,0,smaller.width,smaller.height,null,0,smaller.width),smaller.width,smaller.height)
            assertTrue("Actual detector should find the upstream sample face.",original.isNotEmpty())
            assertTrue(scaled.isNotEmpty())
            assertEquals(128,original.first().second.size)
            assertTrue("Scale should preserve a confident identity match.", FaceMath.cosine(original.first().second,scaled.first().second) > FaceMath.MATCH_THRESHOLD)
        }
    }
}
