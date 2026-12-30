package app.snaptok.download

import android.content.Context
import app.snaptok.R
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal object BundledExtractor {
    const val VERSION = "2026.12.12"
    const val SHA256 = "64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf"
    private const val MAX_VERSION_BYTES = 4096
    private const val MAX_LAUNCHER_LINE = 128
    private val zipSignature = listOf<Byte>(0x50, 0x4b, 3, 4)
    private val dateVersion = Regex("[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(?:\\.[0-9]{6})?")
    private val versionAssignment = Regex("(?m)^__version__ = '([^']+)'$")
    private val channelAssignment = Regex("(?m)^CHANNEL = '([^']+)'$")
    private val originAssignment = Regex("(?m)^ORIGIN = '([^']+)'$")
    private val digestRecord = Regex("[0-9a-f]{64}\n(?:[0-9a-f]{64}\n)?")

    data class ReleaseMetadata(val version: String, val channel: String?, val origin: String?)

    /** Settings and first use must agree even if the previous app left an older archive on disk. */
    fun retainedVersion(target: File): String? = when (trustedDigest(target)) {
        null -> null
        SHA256 -> VERSION
        else -> readVersion(target)?.takeUnless { isNewerVersion(VERSION, it) }
    }

    @Synchronized
    fun install(context: Context, target: File): String {
        retainedVersion(target)?.let { return it }
        val directory = requireNotNull(target.parentFile)
        Files.createDirectories(directory.toPath())
        val staged = File.createTempFile("bundled-", ".tmp", directory)
        try {
            context.resources.openRawResource(R.raw.ytdlp).use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            check(digest(staged) == SHA256) { "Bundled extractor integrity check failed" }
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { staged.delete() }
        return VERSION
    }

    /** Write both digests before replacing the archive so either side of the move can recover. */
    fun recordVerifiedUpdate(target: File, verifiedDigest: String) {
        val record = recordFile(target)
        val staged = File.createTempFile("yt-dlp-update-record-", ".tmp", record.parentFile)
        try {
            val prior = trustedDigest(target)?.takeUnless { it == SHA256 || it == verifiedDigest }
            val hashes = listOfNotNull(verifiedDigest, prior).joinToString("\n", postfix = "\n")
            staged.outputStream().use {
                it.write(hashes.toByteArray(Charsets.US_ASCII))
                it.fd.sync()
            }
            Files.move(staged.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
    }

    private fun trustedDigest(target: File): String? {
        if (!target.isFile || target.length() !in 1..EngineRelease.MAX_ENGINE_BYTES) return null
        val actual = try {
            digest(target)
        } catch (_: IOException) {
            return null
        }
        if (actual == SHA256) return actual
        val record = recordFile(target)
        val length = record.length()
        if (length != 65L && length != 130L) return null
        val hashes = try {
            record.readText(Charsets.US_ASCII)
        } catch (_: IOException) {
            return null
        }
        return actual.takeIf { digestRecord.matches(hashes) && hashes.lineSequence().any { hash -> hash == actual } }
    }

    private fun recordFile(target: File) = File(target.parentFile, target.name + ".sha256")

    fun isVersion(value: String) = dateVersion.matches(value)

    /** Semantic tuple comparison for yt-dlp date versions (YYYY.MM.DD[.patch]). */
    fun isNewerVersion(candidate: String, installed: String): Boolean {
        val cand = parseVersionTuple(candidate) ?: return false
        val curr = parseVersionTuple(installed) ?: return true
        for (i in 0 until maxOf(cand.size, curr.size)) {
            val a = cand.getOrElse(i) { 0L }
            val b = curr.getOrElse(i) { 0L }
            if (a != b) return a > b
        }
        return false
    }

    private fun parseVersionTuple(version: String): List<Long>? {
        if (!isVersion(version)) return null
        return version.split('.').map { it.toLongOrNull() ?: return null }
    }

    fun readVersion(payload: File): String? = readReleaseMetadata(payload)?.version

    /**
     * Reads what yt-dlp recorded about its own release, or returns null if [payload] is not such an archive.
     *
     * An official release file has a line such as `#!/usr/bin/env python3` before its zip data. Python accepts that, but
     * Android's ZipFile does not, so the entries are read in order from the point where the zip data starts.
     */
    fun readReleaseMetadata(payload: File): ReleaseMetadata? {
        if (!payload.isFile) return null
        return try {
            payload.inputStream().use { file ->
                val start = zipStart(file) ?: return null
                file.channel.position(start)
                val bytes = ZipInputStream(file.buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: return null
                        if (entry.name == "yt_dlp/version.py") break
                    }
                    zip.readAtMost(MAX_VERSION_BYTES + 1)
                }
                if (bytes.size !in 1..MAX_VERSION_BYTES) return null
                val text = bytes.toString(Charsets.UTF_8)
                val version = versionAssignment.find(text)?.groupValues?.get(1)?.takeIf(::isVersion) ?: return null
                ReleaseMetadata(
                    version,
                    channelAssignment.find(text)?.groupValues?.get(1),
                    originAssignment.find(text)?.groupValues?.get(1),
                )
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            // An entry name that is not valid text.
            null
        }
    }

    /** Where the zip data starts: at once, or right after one short `#!` line. Nothing else may come before it. */
    private fun zipStart(input: InputStream): Long? {
        val head = input.readAtMost(MAX_LAUNCHER_LINE + zipSignature.size)
        val launcher = head.size > 1 && head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()
        val start = if (launcher) head.indexOf('\n'.code.toByte()) + 1 else 0
        return start.toLong().takeIf { head.drop(start).take(zipSignature.size) == zipSignature }
    }

    private fun InputStream.readAtMost(limit: Int): ByteArray {
        val bytes = ByteArray(limit)
        var size = 0
        while (size < limit) {
            val count = read(bytes, size, limit - size)
            if (count < 0) break
            size += count
        }
        return bytes.copyOf(size)
    }

    fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}
