package app.snaptok.download

import android.content.Context
import android.os.Build
import android.os.Process
import app.snaptok.BuildConfig
import app.snaptok.R
import app.snaptok.data.DownloadJob
import app.snaptok.security.PublicNetworkGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** [stdout] still holds the skip notices when a post was only partly downloaded. */
internal open class NativeExtractorException(message: String, val stdout: String = "") : IOException(message)

/** Runs a made-up post and a made-up link through the plugins. Only the marked lines count, so other output does not matter. */
internal object PluginCheck {
    val URLS = listOf("snaptokcheck:post", "snaptokcheck:link")
    private const val MARK = "SNAPTOK-CHECK "
    const val TEMPLATE = "$MARK%(.{playlist_index,snaptok_kind,snaptok_count,height})j"

    fun passed(output: String): Boolean {
        val items = output.lines().filter { it.startsWith(MARK) }.map { line ->
            val item = runCatching { JSONObject(line.removePrefix(MARK)) }.getOrNull() ?: return false
            "${item.optInt("playlist_index")} ${item.optString("snaptok_kind")} ${item.optInt("snaptok_count")} ${item.optInt("height")}"
        }
        // The source leaves out item 2 and prefers the smaller of the two videos. The last line is the link, kept inside X.
        return items == listOf("1 photo 3 0", "2 unavailable 3 0", "3 video 3 1080", "0 inside 0 360")
    }
}

/** The APK supplies executables through Android's native library directory. */
internal class NativeExtractor(private val context: Context) {
    private val nativeDirectory by lazy { File(context.applicationInfo.nativeLibraryDir) }
    private val extractor = File(context.noBackupFilesDir, "snaptok-extractor/ytdlp")
    private val runtimeDirectory = File(context.noBackupFilesDir, "snaptok-runtime-${BuildConfig.VERSION_CODE}")
    private val pluginDirectory = File(runtimeDirectory, "snaptok-plugins")
    private val python by lazy { File(nativeDirectory, "libsnaptok_python.so") }
    private val quickjs by lazy { File(nativeDirectory, "libqjs.so") }
    private val ffmpeg by lazy { File(nativeDirectory, "libffmpeg.so") }
    private var runtimeReady = false
    private var lastCaFingerprint: String? = null
    private val healthChanges = MutableStateFlow(0)
    val healthRevision = healthChanges.asStateFlow()

    fun execute(arguments: List<String>, progress: (Int) -> Unit = {}): String {
        prepare()
        return run(extractor, arguments, progress)
    }

    fun update(): String = try {
        try {
            prepare()
        } catch (error: IOException) {
            throw EnginePreparationException(error)
        }
        EngineRelease(EngineSignature.upstream(context)).update(extractor) { staged ->
            val reported = run(staged, listOf("--version"))
            if (!acceptsPlugins(staged)) {
                throw EngineUpdateException("The new download engine does not work with this version of SnapTok. Check for a SnapTok app update.")
            }
            reported
        }
    } finally {
        healthChanges.update { it + 1 }
    }

    /** Every video download uses SnapTok's plugins, so an engine that cannot run them must not be installed. */
    internal fun acceptsPlugins(payload: File = extractor): Boolean {
        prepare()
        val job = DownloadJob("check", "https://www.instagram.com/p/check/")
        val options = nativeDownloadOptions(job, context.cacheDir) +
            listOf("--simulate", "--print", PluginCheck.TEMPLATE, "--") + PluginCheck.URLS
        val output = try {
            run(payload, options)
        } catch (error: NativeExtractorException) {
            // The made-up post contains a photo, which always ends the run with an error.
            error.stdout
        }
        return PluginCheck.passed(output)
    }

    fun version(): String = BundledExtractor.readVersion(extractor) ?: BundledExtractor.VERSION

    fun systemCaRootCount(): Int = systemCertificateFiles()?.size ?: 0

    @Synchronized
    private fun prepare() {
        if (!runtimeReady) {
            listOf(python, quickjs, ffmpeg).forEach { check(it.canExecute()) { "The Android download runtime is incomplete." } }
            if (!runtimeDirectory.isDirectory) installRuntime()
            pruneStaleRuntimes()
            ensurePythonNetworkGuard()
            installPlugins()
            BundledExtractor.install(context, extractor)
            runtimeReady = true
            healthChanges.update { it + 1 }
        }
        refreshSystemCaBundleIfNeeded()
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
            writeSystemCaBundle(staged)
            installPythonNetworkGuard(staged)
            try {
                Files.move(staged.toPath(), runtimeDirectory.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (error: IOException) {
                if (!runtimeDirectory.isDirectory) throw error
            }
        } finally {
            staged.deleteRecursively()
        }
    }

    private fun pruneStaleRuntimes() {
        val currentName = runtimeDirectory.name
        context.noBackupFilesDir.listFiles().orEmpty().forEach { entry ->
            if (entry.isDirectory && entry.name.startsWith("snaptok-runtime-") && entry.name != currentName) {
                runCatching { entry.deleteRecursively() }
            }
        }
    }

    private fun ensurePythonNetworkGuard() {
        val guardFile = File(runtimeDirectory, "lib/python3.14/sitecustomize.py")
        val existing = if (guardFile.isFile) runCatching { guardFile.readText() }.getOrNull() else null
        if (existing != null && PublicNetworkGuard.PYTHON_GUARD_VERSION in existing) return
        installPythonNetworkGuard(runtimeDirectory)
    }

    private fun installPlugins() {
        for ((resource, path) in plugins) {
            val target = File(pluginDirectory, "snaptok/yt_dlp_plugins/$path")
            val content = context.resources.openRawResource(resource).use { it.readBytes() }
            if (target.isFile && target.readBytes().contentEquals(content)) continue
            val folder = requireNotNull(target.parentFile)
            check(folder.isDirectory || folder.mkdirs()) { "Could not create the plugin directory" }
            val staged = File.createTempFile("plugin-", ".tmp", folder)
            try {
                staged.writeBytes(content)
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                staged.delete()
            }
        }
    }

    private fun installPythonNetworkGuard(root: File) {
        val libDir = File(root, "lib/python3.14")
        if (!libDir.isDirectory && !libDir.mkdirs()) return
        val staged = File.createTempFile("sitecustomize-", ".tmp", libDir)
        try {
            staged.writeText(PublicNetworkGuard.PYTHON_SITECUSTOMIZE, Charsets.UTF_8)
            Files.move(
                staged.toPath(),
                File(libDir, "sitecustomize.py").toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            staged.delete()
        }
    }

    /**
     * Rebuilds `android-ca.pem` whenever Android's Project Mainline Conscrypt APEX updates
     * or revokes system root CAs, preventing stale trust stores between SnapTok APK updates.
     */
    private fun refreshSystemCaBundleIfNeeded() {
        val certs = systemCertificateFiles() ?: throw IOException("The Android system certificate store could not be read.")
        val fingerprint = fingerprintCertificates(certs)
        val pemFile = File(runtimeDirectory, "android-ca.pem")
        val fpFile = File(runtimeDirectory, "android-ca.fingerprint")
        if (pemFile.isFile && lastCaFingerprint == fingerprint) return
        val storedFingerprint = if (fpFile.isFile) runCatching { fpFile.readText().trim() }.getOrNull() else null
        if (pemFile.isFile && storedFingerprint == fingerprint) {
            lastCaFingerprint = fingerprint
            return
        }
        writeSystemCaBundle(runtimeDirectory, certs, fingerprint)
        lastCaFingerprint = fingerprint
    }

    private fun systemCertificateFiles(): List<File>? = listOf(
        File("/apex/com.android.conscrypt/cacerts"),
        File("/system/etc/security/cacerts"),
    ).firstNotNullOfOrNull { directory ->
        directory.listFiles { file -> certificateName.matches(file.name) && file.isFile }
            ?.takeIf { it.isNotEmpty() }
            ?.sortedBy(File::getName)
    }

    private fun fingerprintCertificates(files: List<File>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        files.forEach { file ->
            digest.update("${file.parentFile?.name}/${file.name}:${file.length()}:${file.lastModified()}\n".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeSystemCaBundle(
        targetDir: File,
        certs: List<File>? = null,
        fingerprint: String? = null,
    ) {
        val systemCertificates = certs ?: systemCertificateFiles()
            ?: throw IOException("The Android system certificate store could not be read.")
        val computedFp = fingerprint ?: fingerprintCertificates(systemCertificates)
        val stagedPem = File.createTempFile("android-ca-", ".pem.tmp", targetDir)
        val stagedFp = File.createTempFile("android-ca-", ".fp.tmp", targetDir)
        try {
            stagedPem.outputStream().buffered().use { output ->
                systemCertificates.forEach { file ->
                    file.inputStream().use { input -> input.copyTo(output) }
                    output.write('\n'.code)
                }
            }
            stagedFp.writeText(computedFp, Charsets.UTF_8)
            Files.move(
                stagedPem.toPath(),
                File(targetDir, "android-ca.pem").toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            Files.move(
                stagedFp.toPath(),
                File(targetDir, "android-ca.fingerprint").toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            stagedPem.delete()
            stagedFp.delete()
        }
    }

    private fun unpackPython(zip: ZipInputStream, destination: File) {
        val canonicalDestination = destination.canonicalFile
        val canonicalPrefix = canonicalDestination.path + File.separator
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
            val canonicalOutput = output.canonicalFile
            if (canonicalOutput != canonicalDestination && !canonicalOutput.path.startsWith(canonicalPrefix)) {
                throw IOException("The packaged Python runtime contains a path outside its destination.")
            }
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
            "--ignore-config", "--no-plugin-dirs", "--plugin-dirs", pluginDirectory.absolutePath, "--no-allow-unplayable-formats", "--no-cache-dir", "--no-color",
            "--ffmpeg-location", ffmpeg.absolutePath, "--js-runtimes", "quickjs:${quickjs.absolutePath}",
        ) + arguments
        val caBundlePath = File(runtimeDirectory, "android-ca.pem").absolutePath
        val builder = ProcessBuilder(command).directory(runtimeDirectory)
        builder.environment().apply {
            put("HOME", runtimeDirectory.absolutePath)
            put("TMPDIR", context.cacheDir.absolutePath)
            put("PYTHONHOME", runtimeDirectory.absolutePath)
            put("PYTHONDONTWRITEBYTECODE", "1")
            put("PYTHONNOUSERSITE", "1")
            remove("PYTHONPATH")
            put("LD_LIBRARY_PATH", File(runtimeDirectory, "lib").absolutePath)
            put("SSL_CERT_FILE", caBundlePath)
            put("REQUESTS_CA_BUNDLE", caBundlePath)
            put("SNAPTOK_BLOCK_PRIVATE_NET", "1")
        }
        val process = builder.start()
        process.outputStream.close()
        val stdout = ProcessLog(process.inputStream, progress)
        val stderr = ProcessLog(process.errorStream, maxChars = MAX_STDERR_CHARS, rollingTail = true)
        try {
            val result = process.waitFor()
            stdout.join()
            stderr.join()
            if (result != 0) throw NativeExtractorException(stderr.failureText(), stdout.text())
            return stdout.collect()
        } finally {
            // The native launcher terminates its process group, including FFmpeg and QuickJS.
            if (process.isAlive) process.destroy()
            stdout.close()
            stderr.close()
        }
    }

    internal class ProcessLog(
        input: java.io.InputStream,
        progress: ((Int) -> Unit)? = null,
        private val maxChars: Long = MAX_LOG_CHARS,
        private val rollingTail: Boolean = false,
    ) {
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
                    val addition = line.length + 1L
                    if (output.length.toLong() + addition <= maxChars) {
                        output.appendLine(line)
                    } else if (rollingTail) {
                        val boundedLine = if (line.length.toLong() > maxChars) line.takeLast(maxChars.toInt()) else line
                        val overflow = (output.length.toLong() + boundedLine.length + 1L - maxChars).coerceAtLeast(0L).toInt()
                        if (overflow > 0 && overflow <= output.length) {
                            output.delete(0, overflow)
                        } else if (overflow > output.length) {
                            output.setLength(0)
                        }
                        output.appendLine(boundedLine)
                    } else {
                        truncated = true
                    }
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
        fun text(): String = output.toString()
        fun failureText(): String = output.toString().ifBlank { "The download engine exited before returning media." }
        fun close() { runCatching { stream.close() } }
    }

    private companion object {
        const val MAX_RUNTIME_BYTES = 192 * 1024 * 1024L
        const val MAX_RUNTIME_ENTRIES = 16_000
        const val MAX_LOG_CHARS = 8 * 1024 * 1024L
        const val MAX_STDERR_CHARS = 256 * 1024L
        val plugins = mapOf(
            R.raw.snaptok_instagram to "extractor/snaptok_instagram.py",
            R.raw.snaptok_x to "extractor/snaptok_x.py",
            R.raw.snaptok_plan to "postprocessor/snaptok_plan.py",
        )
        val bit64Abis = setOf("arm64-v8a", "x86_64")
        val invalidPathSegments = setOf("", ".", "..")
        val certificateName = Regex("[a-f0-9]{8}\\.[0-9]+")
        val progressLine = Regex("\\[download]\\s+([0-9]+(?:\\.[0-9]+)?)%.*")
    }
}
