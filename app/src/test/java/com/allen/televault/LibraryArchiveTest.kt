package com.allen.televault

import com.allen.televault.data.repository.LibraryArchive
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.AEADBadTagException

class LibraryArchiveTest {
    private val secret = "test fixture only".toCharArray()
    private val payload = ByteArray(2048) { it.toByte() }

    @Test fun recoveryDoesNotRequireAnInstallationKey() {
        val copy = LibraryArchive.seal(payload, secret, 12, -20)
        assertArrayEquals(payload, LibraryArchive.open(copy, secret.copyOf(), 12, -20))
        assertFalse(copy.contentEquals(LibraryArchive.seal(payload, secret, 12, -20)))
    }

    @Test fun recoveryRejectsWrongStorageWrongPassphraseAndModifiedBytes() {
        val copy = LibraryArchive.seal(payload, secret, 12, -20)
        for ((account, chat) in listOf(11L to -20L, 12L to -21L)) {
            assertThrows(AEADBadTagException::class.java) { LibraryArchive.open(copy, secret, account, chat) }
        }
        assertThrows(AEADBadTagException::class.java) {
            LibraryArchive.open(copy, "wrong test phrase".toCharArray(), 12, -20)
        }
        copy[120] = (copy[120].toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { LibraryArchive.open(copy, secret, 12, -20) }
        assertThrows(IllegalArgumentException::class.java) { LibraryArchive.open(copy.copyOf(32), secret, 12, -20) }
        copy[0] = 2
        assertThrows(IllegalArgumentException::class.java) { LibraryArchive.open(copy, secret, 12, -20) }
    }
}
