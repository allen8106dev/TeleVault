package com.allen.televault.data.people

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FaceFeatureCipher @Inject constructor() {
    private var cachedKey: SecretKey? = null // Android Keystore handle, never exported key bytes.
    internal fun encryptPreview(bytes: ByteArray, identity: String): ByteArray {
        require(bytes.size in 1..524288)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key()); updateAAD(identity.toByteArray(Charsets.UTF_8))
        }
        return cipher.iv + cipher.doFinal(bytes)
    }
    internal fun decryptPreview(bytes: ByteArray, identity: String): ByteArray {
        require(bytes.size in 29..524316)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            updateAAD(identity.toByteArray(Charsets.UTF_8))
        }
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
    @Synchronized private fun key(): SecretKey {
        cachedKey?.let { return it }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("televault_people_features_v1", null) as? SecretKey)?.let { cachedKey = it; return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("televault_people_features_v1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey().also { cachedKey = it }
    }
    fun encrypt(vector: FloatArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val plain = ByteBuffer.allocate(vector.size * 4).apply { vector.forEach(::putFloat) }.array()
        return try { cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
    }
    fun decrypt(bytes: ByteArray): FloatArray {
        require(bytes.size == 12 + 128 * 4 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try { ByteBuffer.wrap(plain).let { buffer -> FloatArray(128) { buffer.float } } } finally { plain.fill(0) }
    }
}
