package app.snaptok.download

import android.content.Context
import app.snaptok.R
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile

internal object BundledExtractor {
    const val VERSION = "2026.11.23"
    const val SHA256 = "e8665ed64d6b9172773e812f891fb707a0cb1ee8d9ef4fc1acb00cabee4c5256"
    private val dateVersion = Regex("[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(?:\\.[0-9]{6})?")
    private val versionAssignment = Regex("(?m)^__version__ = '([^']+)'$")

    @Synchronized
    fun install(context: Context, target: File) {
        if (readVersion(target)?.let { !isNewerVersion(VERSION, it) } == true) return
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the extractor directory" }
        val staged = File.createTempFile("bundled-", ".tmp", directory)
        try {
            context.resources.openRawResource(R.raw.ytdlp).use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            check(digest(staged) == SHA256) { "Bundled extractor integrity check failed" }
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { staged.delete() }
    }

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

    fun readVersion(payload: File): String? {
        if (!payload.isFile) return null
        return runCatching {
            ZipFile(payload).use { zip ->
                val entry = zip.getEntry("yt_dlp/version.py") ?: return null
                if (entry.size !in 1..4096) return null
                val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                versionAssignment.find(text)?.groupValues?.get(1)?.takeIf(::isVersion)
            }
        }.getOrNull()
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
