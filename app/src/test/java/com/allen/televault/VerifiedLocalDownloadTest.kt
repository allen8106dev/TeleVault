package com.allen.televault

import com.allen.televault.data.repository.VaultRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VerifiedLocalDownloadTest {
    @Test fun missingStaleLocalPathIsTreatedAsUnavailableSoCloudDownloadCanContinue() = runBlocking {
        val missing = File.createTempFile("televault-stale-", ".bin").apply { delete() }

        assertFalse(VaultRepository.verifiedFileMatches(missing, 4, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"))
    }

    @Test fun onlySizeAndDigestMatchingLocalFileIsReusable() = runBlocking {
        val local = File.createTempFile("televault-verified-", ".bin")
        try {
            local.writeBytes("hello".toByteArray())
            assertTrue(VaultRepository.verifiedFileMatches(local, 5, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"))
            assertFalse(VaultRepository.verifiedFileMatches(local, 4, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"))
        } finally {
            local.delete()
        }
    }
}
