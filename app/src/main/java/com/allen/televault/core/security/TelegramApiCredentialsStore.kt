package com.allen.televault.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** Keeps the Telegram application credentials local to this install and encrypted at rest. */
@Singleton
class TelegramApiCredentialsStore @Inject constructor(@param:ApplicationContext private val context: Context) {
    data class Credentials(val apiId: Int, val apiHash: String)

    @Synchronized
    fun load(): Credentials? {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val encrypted = preferences.getString(ENCRYPTED, null) ?: return null
        val iv = Base64.decode(preferences.getString(IV, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        val plaintext = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP))
        return try {
            val value = String(plaintext, StandardCharsets.UTF_8)
            val separator = value.indexOf('\n')
            if (separator <= 0) null else {
                val id = value.substring(0, separator).toIntOrNull() ?: return null
                val hash = value.substring(separator + 1)
                if (valid(id, hash)) Credentials(id, hash) else null
            }
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    fun save(apiId: String, apiHash: String) {
        val id = apiId.trim().toIntOrNull()
        val hash = apiHash.trim()
        require(id != null && valid(id, hash)) { "Enter a valid Telegram API ID and 32-character API hash." }
        val bytes = "$id\n$hash".toByteArray(StandardCharsets.UTF_8)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            check(preferences.edit()
                .putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(ENCRYPTED, Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP))
                .commit()) { "Could not save Telegram API credentials on this device." }
        } finally {
            bytes.fill(0)
        }
    }

    private fun valid(id: Int, hash: String) = id > 0 && hash.matches(Regex("[a-fA-F0-9]{32}"))

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(KEY_ALIAS, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
    }

    private companion object {
        const val PREFERENCES = "telegram_api_credentials"
        const val ENCRYPTED = "encrypted"
        const val IV = "iv"
        const val KEY_ALIAS = "televault_telegram_api_wrapper"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
