package app.snaptok.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import app.snaptok.core.VideoLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Locale
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CookieVaultKeyInvalidatedException(message: String, cause: Throwable? = null) : IOException(message, cause)
class CookieVaultCorruptedException(message: String, cause: Throwable? = null) : IOException(message, cause)

data class CookieDomainStatus(
    val domain: String,
    val cookieCount: Int,
    val activeCount: Int,
    val expiredCount: Int,
    val earliestExpiryEpochSec: Long? = null,
    val enabled: Boolean = true,
) {
    fun isExpiringSoon(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        val exp = earliestExpiryEpochSec ?: return false
        return exp in (nowEpochSec + 1)..(nowEpochSec + EXPIRING_SOON_SECONDS)
    }

    val isFullyExpired: Boolean get() = activeCount == 0 && expiredCount > 0

    companion object {
        const val EXPIRING_SOON_SECONDS = 7L * 24L * 3600L
    }
}

data class CookieVaultSummary(
    val cookieCount: Int,
    val domainCount: Int,
    val updatedAt: Long,
    val expiredCount: Int = 0,
    val expiringSoonCount: Int = 0,
    val domains: List<CookieDomainStatus> = emptyList(),
    val allowGenericSites: Boolean = false,
)

/**
 * Encrypts user-supplied Netscape `cookies.txt` files at rest under `noBackupFilesDir/vault/`
 * using an Android Keystore AES-256-GCM key (StrongBox-preferred with TEE fallback),
 * and materialises domain-scoped owner-only (`0600`) temporary cookie files exclusively
 * for the lifetime of a single `yt-dlp` invocation.
 */
class CookieVault(
    private val vaultDir: File,
    private val cipherBackend: CipherBackend = AndroidKeystoreCipherBackend(),
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "vault"))

    interface CipherBackend {
        fun encrypt(plain: ByteArray): ByteArray
        fun decrypt(blob: ByteArray): ByteArray
        fun resetKey() {}
    }

    private val lock = Mutex()
    private val dataFile get() = File(vaultDir, "cookies.enc")
    private val metaFile get() = File(vaultDir, "cookies.meta")

    fun hasCookies(): Boolean = dataFile.isFile && dataFile.length() > 16

    fun summary(): CookieVaultSummary? {
        if (!hasCookies() || !metaFile.isFile) return null
        return runCatching { readMeta() }.getOrNull()
    }

    suspend fun importCookies(rawText: String): CookieVaultSummary = lock.withLock {
        withContext(Dispatchers.IO) {
            val nowSec = nowSeconds()
            val parsed = validateNetscapeCookies(rawText, nowSec)
            val existingMeta = runCatching { if (metaFile.isFile) readMeta() else null }.getOrNull()
            val existingEnabled = existingMeta?.domains?.associate { it.domain to it.enabled }.orEmpty()
            val allowGeneric = existingMeta?.allowGenericSites ?: false
            val plainBytes = parsed.normalized.toByteArray(Charsets.UTF_8)
            val encrypted = try {
                try {
                    cipherBackend.encrypt(plainBytes)
                } catch (_: CookieVaultKeyInvalidatedException) {
                    cipherBackend.resetKey()
                    cipherBackend.encrypt(plainBytes)
                }
            } finally {
                plainBytes.fill(0)
            }

            ensureOwnerDir(vaultDir)
            val temp = createOwnerFile(vaultDir, "cookies-${UUID.randomUUID()}.enc.tmp")
            try {
                temp.writeBytes(encrypted)
                restrictOwnerOnly(temp)
                if (dataFile.exists() && !dataFile.delete()) {
                    throw IOException("Could not replace existing encrypted cookies.")
                }
                check(temp.renameTo(dataFile)) { "Could not save encrypted cookies." }
                restrictOwnerOnly(dataFile)
            } catch (error: Exception) {
                secureDelete(temp)
                throw error
            }

            val mergedDomains = parsed.domains.map { status ->
                status.copy(enabled = existingEnabled[status.domain] ?: true)
            }
            val summary = CookieVaultSummary(
                cookieCount = parsed.cookieCount,
                domainCount = mergedDomains.size,
                updatedAt = System.currentTimeMillis(),
                expiredCount = parsed.expiredCount,
                expiringSoonCount = parsed.expiringSoonCount,
                domains = mergedDomains,
                allowGenericSites = allowGeneric,
            )
            writeMeta(summary)
            summary
        }
    }

    suspend fun setDomainEnabled(domain: String, enabled: Boolean): CookieVaultSummary? = lock.withLock {
        withContext(Dispatchers.IO) {
            val current = summary() ?: return@withContext null
            val target = domain.lowercase(Locale.ROOT)
            val updated = current.copy(
                domains = current.domains.map { if (it.domain == target) it.copy(enabled = enabled) else it },
            )
            writeMeta(updated)
            updated
        }
    }

    suspend fun setAllowGenericSites(allow: Boolean): CookieVaultSummary? = lock.withLock {
        withContext(Dispatchers.IO) {
            val current = summary() ?: return@withContext null
            val updated = current.copy(allowGenericSites = allow)
            writeMeta(updated)
            updated
        }
    }

    suspend fun clear() = lock.withLock {
        withContext(Dispatchers.IO) {
            secureDelete(dataFile)
            secureDelete(metaFile)
            runCatching { cipherBackend.resetKey() }
        }
    }

    /**
     * Sweeps any orphaned plaintext temp cookie files left in `cacheDir/vault-tmp/`
     * if the Android process was force-killed during an active download.
     */
    fun sweepStaleTempFiles(cacheDir: File) {
        val tmpRoot = File(cacheDir, VAULT_TMP_DIR)
        if (!tmpRoot.isDirectory) return
        tmpRoot.listFiles().orEmpty().forEach { entry ->
            if (entry.isFile) secureDelete(entry)
            else entry.deleteRecursively()
        }
    }

    /**
     * Materialises only cookies scoped to [targetUrl]'s allowed domain family and skips
     * expired or user-disabled domains. Passes `null` to [block] if no active cookies match
     * [targetUrl], avoiding cross-domain cookie exposure on redirects or open HTTPS sites.
     */
    suspend fun <T> useScopedTempFile(
        cacheDir: File,
        targetUrl: String,
        enabled: () -> Boolean = { true },
        block: suspend (File?) -> T,
    ): T {
        val scopedBytes = lock.withLock {
            withContext(Dispatchers.IO) {
                if (!enabled()) return@withContext null
                if (!hasCookies()) throw IOException("No cookies are stored in the Cookies Vault.")
                val meta = try {
                    readMeta()
                } catch (error: IOException) {
                    throw CookieVaultCorruptedException("Could not read Cookies Vault settings.", error)
                }
                val decrypted = cipherBackend.decrypt(dataFile.readBytes())
                try {
                    val raw = decrypted.toString(Charsets.UTF_8)
                    val filtered = filterNetscapeForTarget(
                        raw = raw,
                        targetUrl = targetUrl,
                        nowEpochSec = nowSeconds(),
                        disabledDomains = meta.domains.filterNot { it.enabled }.map { it.domain }.toSet(),
                        allowGenericSites = meta.allowGenericSites,
                    )
                    filtered?.toByteArray(Charsets.UTF_8)
                } finally {
                    decrypted.fill(0)
                }
            }
        }
        if (scopedBytes == null) {
            return block(null)
        }
        return materializeTempBytes(cacheDir, scopedBytes) { file -> block(file) }
    }

    suspend fun <T> useTempFile(cacheDir: File, block: suspend (File) -> T): T {
        val plain = lock.withLock {
            withContext(Dispatchers.IO) {
                if (!hasCookies()) throw IOException("No cookies are stored in the Cookies Vault.")
                cipherBackend.decrypt(dataFile.readBytes())
            }
        }
        return materializeTempBytes(cacheDir, plain, block)
    }

    private suspend fun <T> materializeTempBytes(
        cacheDir: File,
        plain: ByteArray,
        block: suspend (File) -> T,
    ): T {
        var tempFile: File? = null
        return try {
            val file = withContext(Dispatchers.IO) {
                val tmpRoot = File(cacheDir, VAULT_TMP_DIR)
                ensureOwnerDir(tmpRoot)
                createOwnerFile(tmpRoot, "c-${UUID.randomUUID()}.txt").also { created ->
                    created.writeBytes(plain)
                    restrictOwnerOnly(created)
                }
            }
            tempFile = file
            block(file)
        } finally {
            plain.fill(0)
            tempFile?.let { file ->
                withContext(Dispatchers.IO) { secureDelete(file) }
            }
        }
    }

    private fun ensureOwnerDir(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Could not create private vault directory.")
        }
        dir.setReadable(false, false)
        dir.setWritable(false, false)
        dir.setExecutable(false, false)
        dir.setReadable(true, true)
        dir.setWritable(true, true)
        dir.setExecutable(true, true)
    }

    private fun createOwnerFile(dir: File, name: String): File {
        val target = File(dir, name)
        runCatching {
            val perms = PosixFilePermissions.fromString("rw-------")
            Files.createFile(target.toPath(), PosixFilePermissions.asFileAttribute(perms))
        }.onFailure {
            if (!target.exists()) target.createNewFile()
            restrictOwnerOnly(target)
        }
        return target
    }

    private fun writeMeta(summary: CookieVaultSummary) {
        ensureOwnerDir(vaultDir)
        val payload = buildString {
            append("version=2\n")
            append("cookieCount=").append(summary.cookieCount).append('\n')
            append("domainCount=").append(summary.domainCount).append('\n')
            append("updatedAt=").append(summary.updatedAt).append('\n')
            append("expiredCount=").append(summary.expiredCount).append('\n')
            append("expiringSoonCount=").append(summary.expiringSoonCount).append('\n')
            append("allowGenericSites=").append(summary.allowGenericSites).append('\n')
            summary.domains.forEach { d ->
                append("domain=")
                    .append(d.domain).append('|')
                    .append(d.cookieCount).append('|')
                    .append(d.activeCount).append('|')
                    .append(d.expiredCount).append('|')
                    .append(d.earliestExpiryEpochSec ?: 0L).append('|')
                    .append(d.enabled).append('\n')
            }
        }
        val tempMeta = createOwnerFile(vaultDir, "cookies-${UUID.randomUUID()}.meta.tmp")
        try {
            tempMeta.writeText(payload)
            restrictOwnerOnly(tempMeta)
            runCatching {
                Files.move(
                    tempMeta.toPath(),
                    metaFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.recoverCatching {
                Files.move(tempMeta.toPath(), metaFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }.getOrThrow()
            restrictOwnerOnly(metaFile)
        } finally {
            if (tempMeta.exists()) tempMeta.delete()
        }
    }

    private fun readMeta(): CookieVaultSummary {
        val lines = metaFile.readLines().filter { it.isNotBlank() }
        val fields = mutableMapOf<String, String>()
        val domains = mutableListOf<CookieDomainStatus>()
        for (line in lines) {
            val key = line.substringBefore('=')
            val value = line.substringAfter('=', "")
            if (key == "domain") {
                val parts = value.split('|')
                if (parts.size == 6 && parts[0].isNotBlank()) {
                    domains += CookieDomainStatus(
                        domain = parts[0],
                        cookieCount = parts[1].toIntOrNull() ?: 0,
                        activeCount = parts[2].toIntOrNull() ?: 0,
                        expiredCount = parts[3].toIntOrNull() ?: 0,
                        earliestExpiryEpochSec = parts[4].toLongOrNull()?.takeIf { it > 0L },
                        enabled = parts[5].toBooleanStrictOrNull() ?: throw IOException("Invalid domain setting."),
                    )
                }
            } else {
                fields[key] = value
            }
        }
        val cookieCount = fields["cookieCount"]?.toIntOrNull()
            ?: throw IOException("Corrupted cookie vault metadata.")
        if (fields["version"] == "2" && (domains.isEmpty() || domains.size != fields["domainCount"]?.toIntOrNull() ||
                domains.distinctBy { it.domain }.size != domains.size || domains.sumOf { it.cookieCount } != cookieCount)) {
            throw IOException("Incomplete Cookies Vault settings.")
        }
        return CookieVaultSummary(
            cookieCount = cookieCount,
            domainCount = fields["domainCount"]?.toIntOrNull() ?: domains.size,
            updatedAt = fields["updatedAt"]?.toLongOrNull() ?: dataFile.lastModified(),
            expiredCount = fields["expiredCount"]?.toIntOrNull() ?: 0,
            expiringSoonCount = fields["expiringSoonCount"]?.toIntOrNull() ?: 0,
            domains = domains,
            allowGenericSites = fields["allowGenericSites"]?.toBooleanStrictOrNull() ?: false,
        )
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
            val length = file.length().coerceAtMost(MAX_BYTES.toLong())
            if (length > 0L) {
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    val zeros = ByteArray(8192)
                    var remaining = length
                    while (remaining > 0L) {
                        val chunk = minOf(zeros.size.toLong(), remaining).toInt()
                        raf.write(zeros, 0, chunk)
                        remaining -= chunk
                    }
                    raf.fd.sync()
                }
            }
        }
        file.delete()
    }

    internal data class ParsedCookies(
        val normalized: String,
        val cookieCount: Int,
        val domainCount: Int,
        val expiredCount: Int = 0,
        val expiringSoonCount: Int = 0,
        val domains: List<CookieDomainStatus> = emptyList(),
    )

    private data class NetscapeLine(
        val rawLine: String,
        val normalizedDomain: String,
        val groupDomain: String,
        val expiryEpochSec: Long,
    )

    companion object {
        const val MAX_BYTES = 1024 * 1024 // 1 MiB cap
        internal const val VAULT_TMP_DIR = "vault-tmp"
        private const val HTTP_ONLY_PREFIX = "#HttpOnly_"

        private val publicSuffixes = setOf(
            "com", "net", "org", "edu", "gov", "mil", "int", "io", "co", "tv", "me", "app", "dev", "ai", "us", "uk", "au",
            "co.uk", "org.uk", "ac.uk", "com.au", "net.au", "org.au", "co.jp", "ne.jp", "or.jp", "com.br", "co.in", "com.cn",
        )

        private val knownPlatformFamilies: List<Pair<Set<String>, Set<String>>> = listOf(
            setOf("youtube.com", "youtu.be") to setOf("youtube.com", "google.com"),
            setOf("tiktok.com") to setOf("tiktok.com"),
            setOf("instagram.com") to setOf("instagram.com"),
            setOf("x.com", "twitter.com") to setOf("x.com", "twitter.com"),
            setOf("facebook.com", "fb.watch") to setOf("facebook.com", "fb.watch"),
            setOf("reddit.com", "redd.it", "v.redd.it") to setOf("reddit.com"),
            setOf("twitch.tv") to setOf("twitch.tv"),
            setOf("vimeo.com") to setOf("vimeo.com"),
            setOf("soundcloud.com") to setOf("soundcloud.com"),
            setOf("pinterest.com", "pin.it") to setOf("pinterest.com"),
            setOf("threads.net", "threads.com") to setOf("threads.net", "threads.com"),
            setOf("bsky.app") to setOf("bsky.app"),
        )

        private val allCoreSocialRoots: Set<String> = knownPlatformFamilies.flatMap { it.second }.toSet()

        internal fun allowedCookieRootsForUrl(targetUrl: String, allowGenericSites: Boolean): Set<String> {
            val host = runCatching { URI(targetUrl).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
            if (host.isBlank()) return emptySet()
            for ((triggers, family) in knownPlatformFamilies) {
                if (triggers.any { domainMatches(host, it) }) return family
            }
            if (!allowGenericSites) return emptySet()
            val group = registrableDomain(host)
            if (group in allCoreSocialRoots) return emptySet()
            return setOf(group)
        }

        internal fun filterNetscapeForTarget(
            raw: String,
            targetUrl: String,
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
            disabledDomains: Set<String> = emptySet(),
            allowGenericSites: Boolean = false,
        ): String? {
            val allowedRoots = allowedCookieRootsForUrl(targetUrl, allowGenericSites)
            if (allowedRoots.isEmpty()) return null
            val parsedLines = parseLines(raw)
            val matched = parsedLines.filter { entry ->
                val isExpired = entry.expiryEpochSec > 0L && entry.expiryEpochSec <= nowEpochSec
                !isExpired &&
                    entry.groupDomain !in disabledDomains &&
                    allowedRoots.any { root -> domainMatches(entry.normalizedDomain, root) }
            }
            if (matched.isEmpty()) return null
            return buildString {
                append("# Netscape HTTP Cookie File\n")
                matched.forEach { append(it.rawLine).append('\n') }
            }
        }

        internal fun validateNetscapeCookies(
            raw: String,
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        ): ParsedCookies {
            val stripped = raw.removePrefix("\uFEFF")
            if (stripped.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
                throw IllegalArgumentException("Cookie file exceeds the 1 MB safety limit.")
            }
            val parsedLines = parseLines(stripped)
            if (parsedLines.isEmpty()) {
                throw IllegalArgumentException("No valid cookies found. Export a Netscape cookies.txt file and try again.")
            }

            val outLines = mutableListOf("# Netscape HTTP Cookie File")
            val byGroup = linkedMapOf<String, MutableList<NetscapeLine>>()
            var expiredTotal = 0
            var expiringSoonTotal = 0

            for (entry in parsedLines) {
                outLines += entry.rawLine
                byGroup.getOrPut(entry.groupDomain) { mutableListOf() } += entry
                val exp = entry.expiryEpochSec
                if (exp > 0L && exp <= nowEpochSec) {
                    expiredTotal++
                } else if (exp in (nowEpochSec + 1)..(nowEpochSec + CookieDomainStatus.EXPIRING_SOON_SECONDS)) {
                    expiringSoonTotal++
                }
            }

            val domainStatuses = byGroup.map { (group, entries) ->
                val expired = entries.count { it.expiryEpochSec > 0L && it.expiryEpochSec <= nowEpochSec }
                val active = entries.size - expired
                val earliestActiveExpiry = entries.asSequence()
                    .map { it.expiryEpochSec }
                    .filter { it > nowEpochSec }
                    .minOrNull()
                CookieDomainStatus(
                    domain = group,
                    cookieCount = entries.size,
                    activeCount = active,
                    expiredCount = expired,
                    earliestExpiryEpochSec = earliestActiveExpiry,
                    enabled = true,
                )
            }

            return ParsedCookies(
                normalized = outLines.joinToString("\n") + "\n",
                cookieCount = parsedLines.size,
                domainCount = domainStatuses.size,
                expiredCount = expiredTotal,
                expiringSoonCount = expiringSoonTotal,
                domains = domainStatuses,
            )
        }

        private fun parseLines(stripped: String): List<NetscapeLine> {
            val lines = stripped.replace("\r\n", "\n").replace("\r", "\n").split('\n')
            val entries = mutableListOf<NetscapeLine>()

            lines.forEachIndexed { idx, rawLine ->
                val lineNumber = idx + 1
                val line = rawLine.trimEnd()
                if (line.isBlank()) return@forEachIndexed
                val isHttpOnly = line.startsWith(HTTP_ONLY_PREFIX, ignoreCase = true)
                if (line.startsWith("#") && !isHttpOnly) return@forEachIndexed

                val candidate = if (isHttpOnly) line.substring(HTTP_ONLY_PREFIX.length) else line
                val fields = candidate.split('\t')
                if (fields.size != 7) {
                    throw IllegalArgumentException("Invalid Netscape cookies.txt line $lineNumber: expected 7 tab-separated columns.")
                }
                val rawDomain = fields[0].trim()
                val includeSubdomains = fields[1].trim().uppercase(Locale.ROOT)
                val path = fields[2].trim()
                val secure = fields[3].trim().uppercase(Locale.ROOT)
                // Some exporters use decimal Unix seconds. Never round a positive fraction down to the session sentinel.
                val rawExpiry = fields[4].trim()
                val seconds = rawExpiry.substringBefore('.')
                val fraction = rawExpiry.substringAfter('.', "")
                val expiry = seconds.toLongOrNull()?.takeIf {
                    '.' !in rawExpiry || (fraction.isNotEmpty() && fraction.all { digit -> digit in '0'..'9' } &&
                        (it > 0L || fraction.all { digit -> digit == '0' }))
                }
                val name = fields[5].trim()

                val normalizedDomain = rawDomain.trimStart('.').lowercase(Locale.ROOT)
                if (rawDomain.isEmpty() || path.isEmpty() || name.isEmpty() ||
                    includeSubdomains !in setOf("TRUE", "FALSE") ||
                    secure !in setOf("TRUE", "FALSE") ||
                    expiry == null || expiry < 0L ||
                    !isValidCookieDomain(normalizedDomain)
                ) {
                    throw IllegalArgumentException("Invalid Netscape cookie entry on line $lineNumber.")
                }
                val normalized = fields.toMutableList().apply { this[4] = expiry.toString() }.joinToString("\t")
                val canonicalLine = if (isHttpOnly) "$HTTP_ONLY_PREFIX$normalized" else normalized
                entries += NetscapeLine(
                    rawLine = canonicalLine,
                    normalizedDomain = normalizedDomain,
                    groupDomain = registrableDomain(normalizedDomain),
                    expiryEpochSec = expiry,
                )
            }
            return entries
        }

        private fun isValidCookieDomain(normalized: String): Boolean {
            if (normalized in publicSuffixes) return false
            if (!VideoLink.isSafePublicHost(normalized)) return false
            return true
        }

        private fun domainMatches(host: String, root: String): Boolean =
            host == root || host.endsWith(".$root")

        internal fun registrableDomain(host: String): String {
            val clean = host.trimStart('.').lowercase(Locale.ROOT)
            val labels = clean.split('.')
            if (labels.size <= 2) return clean
            val lastTwo = "${labels[labels.size - 2]}.${labels.last()}"
            return if (lastTwo in publicSuffixes && labels.size >= 3) {
                "${labels[labels.size - 3]}.$lastTwo"
            } else {
                lastTwo
            }
        }
    }
}

private class AndroidKeystoreCipherBackend : CookieVault.CipherBackend {
    override fun encrypt(plain: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(AAD_V2)
            val iv = cipher.iv
            require(iv.size == IV_LENGTH) { "Unexpected GCM IV length" }
            val ciphertext = cipher.doFinal(plain)
            ByteArray(1 + IV_LENGTH + ciphertext.size).apply {
                this[0] = FORMAT_VERSION_V2
                System.arraycopy(iv, 0, this, 1, IV_LENGTH)
                System.arraycopy(ciphertext, 0, this, 1 + IV_LENGTH, ciphertext.size)
            }
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw CookieVaultKeyInvalidatedException("The device encryption key was reset. Re-import cookies.", error)
        } catch (error: UnrecoverableKeyException) {
            throw CookieVaultKeyInvalidatedException("The device encryption key is unavailable. Re-import cookies.", error)
        } catch (error: InvalidKeyException) {
            throw CookieVaultKeyInvalidatedException("The device encryption key was invalidated. Re-import cookies.", error)
        } catch (error: GeneralSecurityException) {
            throw CookieVaultCorruptedException("Could not encrypt the Cookies Vault.", error)
        }
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        if (blob.size <= 1 + IV_LENGTH) {
            throw CookieVaultCorruptedException("Encrypted cookie vault is corrupted. Clear and re-import cookies.")
        }
        val version = blob[0]
        if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION_V2) {
            throw CookieVaultCorruptedException("Encrypted cookie vault is corrupted. Clear and re-import cookies.")
        }
        val iv = blob.copyOfRange(1, 1 + IV_LENGTH)
        val ciphertext = blob.copyOfRange(1 + IV_LENGTH, blob.size)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            if (version == FORMAT_VERSION_V2) {
                cipher.updateAAD(AAD_V2)
            }
            cipher.doFinal(ciphertext)
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw CookieVaultKeyInvalidatedException("The device encryption key was reset. Clear and re-import cookies.", error)
        } catch (error: UnrecoverableKeyException) {
            throw CookieVaultKeyInvalidatedException("The device encryption key is unavailable. Clear and re-import cookies.", error)
        } catch (error: InvalidKeyException) {
            throw CookieVaultKeyInvalidatedException("The device encryption key was invalidated. Clear and re-import cookies.", error)
        } catch (error: AEADBadTagException) {
            throw CookieVaultCorruptedException("Encrypted cookie vault could not be verified. Clear and re-import cookies.", error)
        } catch (error: GeneralSecurityException) {
            throw CookieVaultCorruptedException("Encrypted cookie vault could not be decrypted. Clear and re-import cookies.", error)
        }
    }

    override fun resetKey() {
        runCatching {
            val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (store.containsAlias(KEY_ALIAS)) {
                store.deleteEntry(KEY_ALIAS)
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return try {
            generateKey(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generateKey(strongBox = false)
        } catch (_: ProviderException) {
            generateKey(strongBox = false)
        }
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (strongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "app.snaptok.cookie_vault.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION_V1: Byte = 1
        private const val FORMAT_VERSION_V2: Byte = 2
        private const val IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        private val AAD_V2 = byteArrayOf(FORMAT_VERSION_V2) + KEY_ALIAS.toByteArray(Charsets.UTF_8)
    }
}
