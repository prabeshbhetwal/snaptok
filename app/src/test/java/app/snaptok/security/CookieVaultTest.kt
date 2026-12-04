package app.snaptok.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CookieVaultTest {
    @get:Rule val temp = TemporaryFolder()

    private class XorTestCipher : CookieVault.CipherBackend {
        override fun encrypt(plain: ByteArray): ByteArray =
            ByteArray(plain.size + 16) { i -> if (i < 16) 0x5A else (plain[i - 16].toInt() xor 0x3C).toByte() }
        override fun decrypt(blob: ByteArray): ByteArray =
            ByteArray(blob.size - 16) { i -> (blob[i + 16].toInt() xor 0x3C).toByte() }
    }

    private val sampleNetscape = """
        # Netscape HTTP Cookie File
        .youtube.com	TRUE	/	TRUE	1893456000	SID	test-token-1
        #HttpOnly_.vimeo.com	TRUE	/	TRUE	1893456000	vuid	test-token-2
    """.trimIndent()

    @Test fun encryptsStoresMaterialisesAndWipesTempCookies() = runBlocking {
        val vaultDir = temp.newFolder("vault")
        val cacheDir = temp.newFolder("cache")
        val vault = CookieVault(vaultDir, XorTestCipher())

        assertFalse(vault.hasCookies())
        val summary = vault.importCookies(sampleNetscape)
        assertTrue(vault.hasCookies())
        assertEquals(2, summary.cookieCount)
        assertEquals(2, summary.domainCount)
        assertEquals(summary, vault.summary())

        // Ciphertext on disk must never contain plaintext cookie values.
        val rawDisk = File(vaultDir, "cookies.enc").readText()
        assertFalse(rawDisk.contains("test-token-1"))
        assertFalse(rawDisk.contains("youtube.com"))

        var createdTemp: File? = null
        val readBack = vault.useTempFile(cacheDir) { file ->
            createdTemp = file
            assertTrue(file.isFile)
            file.readText()
        }
        assertTrue(readBack.contains("test-token-1"))
        assertTrue(readBack.contains("#HttpOnly_.vimeo.com"))
        assertFalse("Temp cookie file must be wiped after use", createdTemp!!.exists())

        // Even when the download callback throws, temp file must still be deleted.
        var failedTemp: File? = null
        try {
            vault.useTempFile(cacheDir) { file ->
                failedTemp = file
                error("Simulated extractor failure")
            }
            fail("Expected failure")
        } catch (_: IllegalStateException) {
            assertFalse("Temp cookie file must be deleted on error", failedTemp!!.exists())
        }

        vault.clear()
        assertFalse(vault.hasCookies())
        assertNull(vault.summary())
    }

    @Test fun rejectsMalformedOrEmptyCookies() = runBlocking {
        val vault = CookieVault(temp.newFolder("vault-bad"), XorTestCipher())
        for (bad in listOf("", "# only comments\n", "not-seven-columns\tfoo", ".site.com\tMAYBE\t/\tTRUE\t123\tk\tv")) {
            try {
                vault.importCookies(bad)
                fail("Expected rejection for: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }
}
