package com.allen.televault

import com.allen.televault.data.people.FaceFeatureCipher
import org.junit.Assert.*
import org.junit.Test

class FaceFeatureCipherTest {
    @Test fun featureEncryptionRoundTripsAndRejectsTampering() {
        val cipher=FaceFeatureCipher()
        val feature=FloatArray(128) { it/128f }
        val encrypted=cipher.encrypt(feature)
        val second=cipher.encrypt(feature)
        assertFalse(encrypted.contentEquals(second))
        assertArrayEquals(feature,cipher.decrypt(encrypted),0f)
        encrypted[encrypted.lastIndex]=(encrypted.last().toInt() xor 1).toByte()
        assertThrows(java.security.GeneralSecurityException::class.java) { cipher.decrypt(encrypted) }
    }
}
