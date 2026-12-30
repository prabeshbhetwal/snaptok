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
        var resetCount = 0
        var failNextEncryptInvalidated = false
        override fun encrypt(plain: ByteArray): ByteArray {
            if (failNextEncryptInvalidated) {
                failNextEncryptInvalidated = false
                throw CookieVaultKeyInvalidatedException("Simulated invalidated key")
            }
            return ByteArray(plain.size + 16) { i -> if (i < 16) 0x5A else (plain[i - 16].toInt() xor 0x3C).toByte() }
        }
        override fun decrypt(blob: ByteArray): ByteArray =
            ByteArray(blob.size - 16) { i -> (blob[i + 16].toInt() xor 0x3C).toByte() }
        override fun resetKey() { resetCount++ }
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

    @Test fun scopesMountedCookiesByTargetHostAndBlocksCrossDomainLeaks() = runBlocking {
        val now = 1_750_000_000L
        val multiSite = """
            .youtube.com	TRUE	/	TRUE	${now + 86_400 * 30}	SID	yt-secret
            .tiktok.com	TRUE	/	TRUE	${now + 86_400 * 2}	sessionid	tt-secret
            #HTTPONLY_.instagram.com	TRUE	/	TRUE	${now - 100}	ds_user_id	ig-expired
            .media.example.org	TRUE	/	TRUE	${now + 86_400 * 10}	m_auth	generic-secret
        """.trimIndent()
        val vault = CookieVault(temp.newFolder("vault-scoped"), XorTestCipher(), nowSeconds = { now })
        val cacheDir = temp.newFolder("cache-scoped")
        val summary = vault.importCookies(multiSite)

        assertEquals(4, summary.cookieCount)
        assertEquals(4, summary.domainCount)
        assertEquals(1, summary.expiredCount)
        assertEquals(1, summary.expiringSoonCount)

        // YouTube target mounts ONLY YouTube cookies (never TikTok, expired IG, or generic).
        val ytContent = vault.useScopedTempFile(cacheDir, "https://www.youtube.com/watch?v=dQw4w9WgXcQ") { file ->
            assertNotNull(file)
            file!!.readText()
        }
        assertTrue(ytContent.contains("yt-secret"))
        assertFalse(ytContent.contains("tt-secret"))
        assertFalse(ytContent.contains("ig-expired"))
        assertFalse(ytContent.contains("generic-secret"))

        // Expired Instagram cookies never mount.
        vault.useScopedTempFile(cacheDir, "https://www.instagram.com/p/Sample123/") { file ->
            assertNull("Expired cookies must not be mounted", file)
        }

        // Open HTTPS host gets ZERO cookies by default (even if generic cookies exist in vault).
        vault.useScopedTempFile(cacheDir, "https://media.example.org/watch/clip-1") { file ->
            assertNull("Generic sites must be blocked by default", file)
        }

        // Opting into generic sites mounts ONLY that exact site, never social cookies.
        vault.setAllowGenericSites(true)
        val genericContent = vault.useScopedTempFile(cacheDir, "https://media.example.org/watch/clip-1") { file ->
            assertNotNull(file)
            file!!.readText()
        }
        assertTrue(genericContent.contains("generic-secret"))
        assertFalse(genericContent.contains("yt-secret"))
        assertFalse(genericContent.contains("tt-secret"))

        // Disabling a domain stops mounting it immediately.
        vault.setDomainEnabled("youtube.com", false)
        vault.useScopedTempFile(cacheDir, "https://www.youtube.com/watch?v=dQw4w9WgXcQ") { file ->
            assertNull(file)
        }
    }

    @Test fun corruptedOrMissingVaultMetadataFailsClosedWithoutMountingDisabledCookies() = runBlocking {
        val now = 1_750_000_000L
        val vaultDir = temp.newFolder("vault-corrupt-meta")
        val cacheDir = temp.newFolder("cache-corrupt-meta")
        val vault = CookieVault(vaultDir, XorTestCipher(), nowSeconds = { now })
        vault.importCookies(".youtube.com\tTRUE\t/\tTRUE\t${now + 86_400}\tSID\tyt-secret")
        vault.setDomainEnabled("youtube.com", false)

        val meta = File(vaultDir, "cookies.meta")
        val valid = meta.readText()
        for (broken in listOf(valid.replace("|false", "|unknown"), valid.substringBefore("domain="), "corrupt", null)) {
            if (broken == null) meta.delete() else meta.writeText(broken)
            val error = runCatching {
                vault.useScopedTempFile(cacheDir, "https://www.youtube.com/") { fail("Must stop before extraction") }
            }.exceptionOrNull()
            assertTrue(error is CookieVaultCorruptedException)
        }
    }

    @Test fun decimalExpiryNormalizesWithoutExtendingValidity() {
        fun parse(expiry: String) = CookieVault.validateNetscapeCookies(
            ".example.org\tTRUE\t/\tTRUE\t$expiry\tfixture\tsynthetic", 1_750_000_000L,
        )
        assertTrue(parse("1750000001.99").normalized.contains("\t1750000001\t"))
        assertEquals(1, parse("1750000000.9").expiredCount)
        assertEquals(0, parse("0.0").expiredCount)
        for (invalid in listOf("NaN", "1.2.3", "2e9", "0.1", "-3.1", "1.", "9223372036854775808.0")) {
            assertThrows(IllegalArgumentException::class.java) { parse(invalid) }
        }
    }

    @Test fun sweepsStaleTempFilesAndAutoRecoversFromKeyInvalidation() = runBlocking {
        val cacheDir = temp.newFolder("cache-sweep")
        val orphanDir = File(cacheDir, CookieVault.VAULT_TMP_DIR).apply { mkdirs() }
        val orphan = File(orphanDir, "c-crashed.txt").apply { writeText("leftover-secret") }
        val cipher = XorTestCipher().apply { failNextEncryptInvalidated = true }
        val vault = CookieVault(temp.newFolder("vault-recover"), cipher)

        vault.sweepStaleTempFiles(cacheDir)
        assertFalse("Orphaned temp cookie file must be wiped on startup sweep", orphan.exists())

        val summary = vault.importCookies(sampleNetscape)
        assertEquals(2, summary.cookieCount)
        assertEquals(1, cipher.resetCount)
    }

    @Test fun rejectsMalformedEmptyAndPublicSuffixCookies() = runBlocking {
        val vault = CookieVault(temp.newFolder("vault-bad"), XorTestCipher())
        for (bad in listOf(
            "",
            "# only comments\n",
            "not-seven-columns\tfoo",
            ".site.com\tMAYBE\t/\tTRUE\t123\tk\tv",
            ".com\tTRUE\t/\tTRUE\t1893456000\tk\tv",
            ".co.uk\tTRUE\t/\tTRUE\t1893456000\tk\tv",
            "localhost\tFALSE\t/\tTRUE\t1893456000\tk\tv",
            "127.0.0.1\tFALSE\t/\tTRUE\t1893456000\tk\tv",
        )) {
            try {
                vault.importCookies(bad)
                fail("Expected rejection for: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }
}
