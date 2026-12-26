package com.allen.televault.data.repository

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Version one uses a new salt per setup and a fresh nonce per file. No installation key is needed to open it. */
internal object LibraryArchive {
    const val MAX_BYTES = 24 * 1024 * 1024
    private val random = SecureRandom()
    fun derive(password: CharArray, salt: ByteArray = ByteArray(16).also(random::nextBytes)): ByteArray {
        require(password.size in 12..256 && salt.size == 16)
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        return try { salt + key } finally { key.fill(0) }
    }

    private fun cipher(mode: Int, material: ByteArray, header: ByteArray, account: Long, chat: Long): Cipher {
        require(account != 0L && chat != 0L && material.size == 48 && header[0] == 1.toByte())
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(material, 16, 32, "AES"), GCMParameterSpec(128, header.copyOfRange(17, 29)))
            updateAAD("TeleVault/library/$account/$chat".toByteArray())
            updateAAD(header)
        }
    }

    fun seal(bytes: ByteArray, password: CharArray, account: Long, chat: Long): ByteArray {
        val material = derive(password)
        return try { sealWithKey(bytes, material, account, chat) } finally { material.fill(0) }
    }

    fun sealWithKey(bytes: ByteArray, material: ByteArray, account: Long, chat: Long): ByteArray {
        require(bytes.size in 1..MAX_BYTES - 45 && material.size == 48)
        val header = ByteArray(29).also(random::nextBytes)
        header[0] = 1
        material.copyInto(header, 1, 0, 16)
        return header + cipher(Cipher.ENCRYPT_MODE, material, header, account, chat).doFinal(bytes)
    }

    fun open(bytes: ByteArray, password: CharArray, account: Long, chat: Long): ByteArray {
        require(bytes.size in 46..MAX_BYTES)
        require(bytes[0] == 1.toByte())
        val material = derive(password, bytes.copyOfRange(1, 17))
        return try {
            cipher(Cipher.DECRYPT_MODE, material, bytes.copyOf(29), account, chat)
                .doFinal(bytes, 29, bytes.size - 29)
        } finally { material.fill(0) }
    }
}
