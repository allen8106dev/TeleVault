package com.allen.televault.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DatabaseKeyStore @Inject constructor(@param:ApplicationContext private val context: Context) {
    /** TDLib's encryption key is wrapped by a non-exportable Android Keystore key. */
    @Synchronized fun key(): String {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "televault_database_wrapper"
        val key = (keyStore.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
        val preferences = context.getSharedPreferences("database_key", Context.MODE_PRIVATE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val encoded = preferences.getString("wrapped", null)
        val raw = if (encoded != null) {
            val iv = Base64.decode(preferences.getString("iv", ""), Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP))
        } else {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(preferences.edit().putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString("wrapped", Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP)).commit())
            bytes
        }
        return Base64.encodeToString(raw, Base64.NO_WRAP).also { raw.fill(0) }
    }
}
