package com.allen.televault.data.people

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class FaceModel(val name: String, val bytes: Long, val sha256: String, val folder: String) {
    val url get() = "https://media.githubusercontent.com/media/opencv/opencv_zoo/47534e27c9851bb1128ccc0102f1145e27f23f98/models/$folder/$name"
}

@Singleton
class FaceModelStore @Inject constructor(@param:ApplicationContext context: Context) {
    private val directory = File(context.noBackupFilesDir, "people-models")
    companion object {
        val DETECTOR = FaceModel("face_detection_yunet_2023mar.onnx", 232589, "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4", "face_detection_yunet")
        val RECOGNIZER = FaceModel("face_recognition_sface_2021dec.onnx", 38696353, "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79", "face_recognition_sface")
    }

    suspend fun prepare(progress: (Long, Long) -> Unit): Pair<File, File> = withContext(Dispatchers.IO) {
        directory.mkdirs()
        suspend fun obtain(model: FaceModel): File {
            val target = File(directory, model.name)
            fun verified() = target.isFile && target.length() == model.bytes && target.inputStream().use { input ->
                val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(65536)
                while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
                digest.digest().joinToString("") { "%02x".format(it) } == model.sha256
            }
            if (verified()) return target
            val partial = File(directory, model.name + ".partial")
            val connection = URL(model.url).openConnection().apply { connectTimeout = 15000; readTimeout = 15000 }
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                connection.getInputStream().use { input -> partial.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer); if (count < 0) break
                        downloaded += count
                        check(downloaded <= model.bytes) { "Recognition model exceeds its verified size." }
                        digest.update(buffer, 0, count); output.write(buffer, 0, count); progress(downloaded, model.bytes)
                    }
                } }
                check(downloaded == model.bytes && digest.digest().joinToString("") { "%02x".format(it) } == model.sha256) { "Recognition model verification failed. No photos were analyzed." }
                check(partial.renameTo(target) || (target.delete() && partial.renameTo(target))) { "Recognition model could not be saved." }
                return target
            } finally { partial.delete(); (connection as? java.net.HttpURLConnection)?.disconnect() }
        }
        obtain(DETECTOR) to obtain(RECOGNIZER)
    }
}
