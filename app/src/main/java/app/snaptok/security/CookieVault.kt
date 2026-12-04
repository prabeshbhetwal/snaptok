package app.snaptok.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class CookieVaultSummary(
    val cookieCount: Int,
    val domainCount: Int,
    val updatedAt: Long,
)

/**
 * Encrypts user-supplied Netscape `cookies.txt` files at rest under `noBackupFilesDir/vault/`
 * using an Android Keystore AES-256-GCM key, and materialises owner-only (`0600`) temporary
 * cookie files exclusively for the lifetime of a single `yt-dlp` invocation.
 */
class CookieVault(
    private val vaultDir: File,
    private val cipherBackend: CipherBackend = AndroidKeystoreCipherBackend(),
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "vault"))

    interface CipherBackend {
        fun encrypt(plain: ByteArray): ByteArray
        fun decrypt(blob: ByteArray): ByteArray
    }

    private val lock = Mutex()
    private val dataFile get() = File(vaultDir, "cookies.enc")
    private val metaFile get() = File(vaultDir, "cookies.meta")

    fun hasCookies(): Boolean = dataFile.isFile && dataFile.length() > 16

    fun summary(): CookieVaultSummary? {
        if (!hasCookies() || !metaFile.isFile) return null
        return runCatching {
            val map = metaFile.readLines().associate { line ->
                line.substringBefore('=') to line.substringAfter('=', "")
            }
            CookieVaultSummary(
                cookieCount = map["cookieCount"]?.toIntOrNull() ?: 0,
                domainCount = map["domainCount"]?.toIntOrNull() ?: 0,
                updatedAt = map["updatedAt"]?.toLongOrNull() ?: dataFile.lastModified(),
            )
        }.getOrNull()
    }

    suspend fun importCookies(rawText: String): CookieVaultSummary = lock.withLock {
        withContext(Dispatchers.IO) {
            val parsed = validateNetscapeCookies(rawText)
            val encrypted = cipherBackend.encrypt(parsed.normalized.toByteArray(Charsets.UTF_8))
            check(vaultDir.isDirectory || vaultDir.mkdirs()) { "Could not create encrypted vault directory." }

            val temp = File(vaultDir, "cookies.enc.tmp")
            temp.writeBytes(encrypted)
            restrictOwnerOnly(temp)
            if (dataFile.exists() && !dataFile.delete()) {
                temp.delete()
                throw IOException("Could not replace existing encrypted cookies.")
            }
            check(temp.renameTo(dataFile)) { "Could not save encrypted cookies." }
            restrictOwnerOnly(dataFile)

            val summary = CookieVaultSummary(parsed.cookieCount, parsed.domainCount, System.currentTimeMillis())
            metaFile.writeText(
                "cookieCount=${summary.cookieCount}\ndomainCount=${summary.domainCount}\nupdatedAt=${summary.updatedAt}\n"
            )
            restrictOwnerOnly(metaFile)
            summary
        }
    }

    suspend fun clear() = lock.withLock {
        withContext(Dispatchers.IO) {
            secureDelete(dataFile)
            secureDelete(metaFile)
        }
    }

    suspend fun <T> useTempFile(cacheDir: File, block: suspend (File) -> T): T {
        val plain = lock.withLock {
            withContext(Dispatchers.IO) {
                if (!hasCookies()) throw IOException("No cookies are stored in the Cookies Vault.")
                cipherBackend.decrypt(dataFile.readBytes())
            }
        }
        val tmpRoot = File(cacheDir, "vault-tmp").apply { mkdirs() }
        val tempFile = File(tmpRoot, "c-${UUID.randomUUID()}.txt")
        return try {
            withContext(Dispatchers.IO) {
                tempFile.writeBytes(plain)
                restrictOwnerOnly(tempFile)
            }
            block(tempFile)
        } finally {
            plain.fill(0)
            secureDelete(tempFile)
        }
    }

    private fun restrictOwnerOnly(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }

    private fun secureDelete(file: File) {
        if (!file.isFile) return
        runCatching {
            val length = file.length().coerceAtMost(MAX_BYTES.toLong()).toInt()
            if (length > 0) file.writeBytes(ByteArray(length))
        }
        file.delete()
    }

    internal data class ParsedCookies(
        val normalized: String,
        val cookieCount: Int,
        val domainCount: Int,
    )

    companion object {
        const val MAX_BYTES = 1024 * 1024 // 1 MiB cap

        internal fun validateNetscapeCookies(raw: String): ParsedCookies {
            val stripped = raw.removePrefix("\uFEFF")
            if (stripped.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
                throw IllegalArgumentException("Cookie file exceeds the 1 MB safety limit.")
            }
            val lines = stripped.replace("\r\n", "\n").replace("\r", "\n").split('\n')
            val outLines = mutableListOf("# Netscape HTTP Cookie File")
            val domains = mutableSetOf<String>()
            var count = 0

            for (rawLine in lines) {
                val line = rawLine.trimEnd()
                if (line.isBlank()) continue
                val isHttpOnly = line.startsWith("#HttpOnly_", ignoreCase = true)
                if (line.startsWith("#") && !isHttpOnly) continue

                val candidate = if (isHttpOnly) line.removePrefix("#HttpOnly_").removePrefix("#httponly_") else line
                val fields = candidate.split('\t')
                if (fields.size != 7) {
                    throw IllegalArgumentException("Invalid Netscape cookies.txt line: expected 7 tab-separated columns.")
                }
                val domain = fields[0].trim()
                val includeSubdomains = fields[1].trim().uppercase()
                val path = fields[2].trim()
                val secure = fields[3].trim().uppercase()
                val expiry = fields[4].trim().toLongOrNull()
                val name = fields[5].trim()

                if (domain.isEmpty() || path.isEmpty() || name.isEmpty() ||
                    includeSubdomains !in setOf("TRUE", "FALSE") ||
                    secure !in setOf("TRUE", "FALSE") ||
                    expiry == null || expiry < 0L
                ) {
                    throw IllegalArgumentException("Invalid Netscape cookie entry for '$domain'.")
                }
                domains += domain.trimStart('.').lowercase()
                count++
                outLines += line
            }

            if (count == 0) {
                throw IllegalArgumentException("No valid cookies found. Export a Netscape cookies.txt file and try again.")
            }
            return ParsedCookies(outLines.joinToString("\n") + "\n", count, domains.size)
        }
    }
}

private class AndroidKeystoreCipherBackend : CookieVault.CipherBackend {
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        require(iv.size == IV_LENGTH) { "Unexpected GCM IV length" }
        val ciphertext = cipher.doFinal(plain)
        return ByteArray(1 + IV_LENGTH + ciphertext.size).apply {
            this[0] = FORMAT_VERSION
            System.arraycopy(iv, 0, this, 1, IV_LENGTH)
            System.arraycopy(ciphertext, 0, this, 1 + IV_LENGTH, ciphertext.size)
        }
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        if (blob.size <= 1 + IV_LENGTH || blob[0] != FORMAT_VERSION) {
            throw IOException("Encrypted cookie vault is corrupted. Clear and re-import cookies.")
        }
        val iv = blob.copyOfRange(1, 1 + IV_LENGTH)
        val ciphertext = blob.copyOfRange(1 + IV_LENGTH, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "app.snaptok.cookie_vault.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
    }
}
