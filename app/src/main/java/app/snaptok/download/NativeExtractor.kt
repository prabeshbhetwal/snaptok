package app.snaptok.download

import android.content.Context
import android.os.Build
import android.os.Process
import app.snaptok.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

internal class NativeExtractorException(message: String) : IOException(message)

/** The APK supplies executables through Android's native library directory. */
internal class NativeExtractor(private val context: Context) {
    private val nativeDirectory by lazy { File(context.applicationInfo.nativeLibraryDir) }
    private val extractor = File(context.noBackupFilesDir, "snaptok-extractor/ytdlp")
    private val runtimeDirectory = File(context.noBackupFilesDir, "snaptok-runtime-${BuildConfig.VERSION_CODE}")
    private val python by lazy { File(nativeDirectory, "libsnaptok_python.so") }
    private val quickjs by lazy { File(nativeDirectory, "libqjs.so") }
    private val ffmpeg by lazy { File(nativeDirectory, "libffmpeg.so") }
    private var runtimeReady = false

    fun execute(arguments: List<String>, progress: (Int) -> Unit = {}): String {
        prepare()
        return run(extractor, arguments, progress)
    }

    fun update(): String {
        prepare()
        val staged = File.createTempFile("yt-dlp-update-", ".zip", extractor.parentFile)
        try {
            val installed = version()
            val candidate = EngineRelease().downloadIfNewer(installed, staged) ?: return installed
            if (run(staged, listOf("--version")).trim() != candidate) throw IOException("The verified engine could not start.")
            Files.move(staged.toPath(), extractor.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return candidate
        } finally {
            staged.delete()
        }
    }

    fun version(): String = BundledExtractor.readVersion(extractor) ?: BundledExtractor.VERSION

    @Synchronized
    private fun prepare() {
        if (runtimeReady) return
        listOf(python, quickjs, ffmpeg).forEach { check(it.canExecute()) { "The Android download runtime is incomplete." } }
        if (!runtimeDirectory.isDirectory) installRuntime()
        BundledExtractor.install(context, extractor)
        runtimeReady = true
    }

    private fun installRuntime() {
        val preferredAbi = when (nativeDirectory.name) {
            "arm" -> "armeabi-v7a"
            "arm64" -> "arm64-v8a"
            "x86_64" -> "x86_64"
            else -> Build.SUPPORTED_ABIS.firstOrNull { (it in bit64Abis) == Process.is64Bit() }
        } ?: throw IOException("SnapTok has no runtime for this Android architecture.")
        val staged = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "snaptok-runtime-").toFile()
        try {
            context.assets.open("native-runtime/$preferredAbi/python.zip").use { asset ->
                ZipInputStream(asset.buffered()).use { zip -> unpackPython(zip, staged) }
            }
            val systemCertificates = listOf(
                File("/apex/com.android.conscrypt/cacerts"), File("/system/etc/security/cacerts")
            ).firstNotNullOfOrNull { directory ->
                directory.listFiles { file -> certificateName.matches(file.name) && file.isFile }
                    ?.takeIf { it.isNotEmpty() }
            } ?: throw IOException("The Android system certificate store could not be read.")
            File(staged, "android-ca.pem").outputStream().buffered().use { output ->
                systemCertificates.sortedBy(File::getName).forEach { file ->
                    file.inputStream().use { input -> input.copyTo(output) }
                    output.write('\n'.code)
                }
            }
            try {
                Files.move(staged.toPath(), runtimeDirectory.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (error: IOException) {
                if (!runtimeDirectory.isDirectory) throw error
            }
        } finally {
            staged.deleteRecursively()
        }
    }

    private fun unpackPython(zip: ZipInputStream, destination: File) {
        val buffer = ByteArray(64 * 1024)
        val names = hashSetOf<String>()
        var bytes = 0L
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name.trimEnd('/')
            if (!(name == "lib" || name.startsWith("lib/")) ||
                name.split('/').any { it in invalidPathSegments } || '\\' in name ||
                !names.add(name) || names.size > MAX_RUNTIME_ENTRIES) {
                throw IOException("The packaged Python runtime contains an invalid entry.")
            }
            val output = File(destination, name)
            if (entry.isDirectory) output.mkdirs()
            else {
                output.parentFile?.mkdirs()
                output.outputStream().buffered().use { file ->
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        bytes += count
                        if (bytes > MAX_RUNTIME_BYTES) throw IOException("The packaged Python runtime is too large.")
                        file.write(buffer, 0, count)
                    }
                }
                if (output.name.contains(".so")) check(output.setReadOnly()) { "Could not protect the Python library." }
            }
            zip.closeEntry()
        }
    }

    private fun run(payload: File, arguments: List<String>, progress: (Int) -> Unit = {}): String {
        val command = listOf(
            python.absolutePath, payload.absolutePath,
            "--ignore-config", "--no-plugin-dirs", "--no-allow-unplayable-formats", "--no-cache-dir", "--no-color",
            "--ffmpeg-location", ffmpeg.absolutePath, "--js-runtimes", "quickjs:${quickjs.absolutePath}",
        ) + arguments
        val builder = ProcessBuilder(command).directory(runtimeDirectory)
        builder.environment().apply {
            put("HOME", runtimeDirectory.absolutePath)
            put("TMPDIR", context.cacheDir.absolutePath)
            put("PYTHONHOME", runtimeDirectory.absolutePath)
            put("PYTHONDONTWRITEBYTECODE", "1")
            put("PYTHONNOUSERSITE", "1")
            remove("PYTHONPATH")
            put("LD_LIBRARY_PATH", File(runtimeDirectory, "lib").absolutePath)
            put("SSL_CERT_FILE", File(runtimeDirectory, "android-ca.pem").absolutePath)
        }
        val process = builder.start()
        process.outputStream.close()
        val stdout = ProcessLog(process.inputStream, progress)
        val stderr = ProcessLog(process.errorStream)
        try {
            val result = process.waitFor()
            stdout.join()
            stderr.join()
            if (result != 0) throw NativeExtractorException(stderr.failureText())
            return stdout.collect()
        } finally {
            // The native launcher terminates its process group, including FFmpeg and QuickJS.
            if (process.isAlive) process.destroy()
            stdout.close()
            stderr.close()
        }
    }

    internal class ProcessLog(input: java.io.InputStream, progress: ((Int) -> Unit)? = null) {
        private val stream = input.bufferedReader(Charsets.UTF_8)
        private val output = StringBuilder()
        private var truncated = false
        private var failure: IOException? = null
        private val thread = Thread {
            try {
                stream.forEachLine { line ->
                    if (progress != null) {
                        val value = progressLine.matchEntire(line)?.groupValues?.get(1)?.toDoubleOrNull()
                        if (value != null) {
                            progress(value.toInt().coerceIn(0, 100))
                            return@forEachLine
                        }
                    }
                    if (output.length.toLong() + line.length + 1 <= MAX_LOG_CHARS) output.appendLine(line)
                    else truncated = true
                }
            } catch (error: IOException) {
                failure = error
            }
        }.apply { isDaemon = true; start() }

        fun join() = thread.join()
        fun collect(): String {
            failure?.let { throw it }
            if (truncated) throw IOException("The download engine returned too much data.")
            return output.toString()
        }
        fun failureText(): String = output.toString().ifBlank { "The download engine exited before returning media." }
        fun close() { runCatching { stream.close() } }
    }

    private companion object {
        const val MAX_RUNTIME_BYTES = 192 * 1024 * 1024L
        const val MAX_RUNTIME_ENTRIES = 16_000
        const val MAX_LOG_CHARS = 8 * 1024 * 1024L
        val bit64Abis = setOf("arm64-v8a", "x86_64")
        val invalidPathSegments = setOf("", ".", "..")
        val certificateName = Regex("[a-f0-9]{8}\\.[0-9]+")
        val progressLine = Regex("\\[download]\\s+([0-9]+(?:\\.[0-9]+)?)%.*")
    }
}
