package app.snaptok.download

import java.io.File

/** The Python launcher owns its helper group. All pipe waits on the app side remain bounded. */
internal fun <T> runEngineProcess(
    builder: ProcessBuilder,
    staging: File? = null,
    progress: TransferProgress? = null,
    drainMs: Long = NativeExtractor.DRAIN_MS,
    result: (exitCode: Int, stdout: NativeExtractor.ProcessLog, stderr: NativeExtractor.ProcessLog) -> T,
): T {
    val process = builder.start()
    process.outputStream.close()
    val stdout = NativeExtractor.ProcessLog(process.inputStream, progress)
    val stderr = NativeExtractor.ProcessLog(process.errorStream, maxChars = NativeExtractor.MAX_STDERR_CHARS, rollingTail = true)
    try {
        val exitCode = ProcessWatchdog.await(process) {
            Triple(stdout.lines, stderr.lines, ProcessWatchdog.stagedFiles(staging))
        }
        if (!stdout.join(drainMs) || !stderr.join(drainMs)) throw StalledEngineException()
        return result(exitCode, stdout, stderr)
    } finally {
        ProcessWatchdog.stop(process)
        stdout.close()
        stderr.close()
    }
}
