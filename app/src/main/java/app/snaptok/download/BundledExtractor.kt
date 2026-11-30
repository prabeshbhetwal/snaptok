package app.snaptok.download

import android.content.Context
import app.snaptok.R
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal object BundledExtractor {
    const val VERSION = "2026.11.23"
    const val SHA256 = "e8665ed64d6b9172773e812f891fb707a0cb1ee8d9ef4fc1acb00cabee4c5256"
    private const val PREVIOUS_SHA256 = "1fa6733c37ea6fb51c99ad8fe785e7b7e5f3246c9b980230329d4fb72ed8d4d6"
    private var ready = false

    @Synchronized
    fun initialize(context: Context) {
        if (ready) return
        val root = File(context.noBackupFilesDir, YoutubeDL.baseName)
        val executable = File(File(root, YoutubeDL.ytdlpDirName), YoutubeDL.ytdlpBin)
        // The wrapper only unpacks missing executables. Upgrade a known bundled copy in place.
        if (!executable.exists() || (YoutubeDL.versionName(context) == null && executable.length() == 3_072_469L && digest(executable) == PREVIOUS_SHA256)) {
            installVerified(executable) { context.resources.openRawResource(R.raw.ytdlp) }
        }
        YoutubeDL.init(context)
        ready = true
    }

    private fun installVerified(target: File, payload: () -> InputStream) {
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the extractor directory" }
        val staged = File.createTempFile("bundled-", ".tmp", directory)
        try {
            payload().use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
            check(digest(staged) == SHA256) { "Bundled extractor integrity check failed" }
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { staged.delete() }
    }

    private fun digest(file: File): String {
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
