package app.snaptok.download

import app.snaptok.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Checks on Android itself that the app can see and end what its launcher left behind. */
class EngineCleanupTest {
    @Test fun aHelperThatOutlivesItsLauncherIsEnded() {
        val stranger = ProcessBuilder("/system/bin/sh", "-c", "exec sleep 60").start()
        try {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val extractor = NativeExtractor(app)
            extractor.execute(listOf("--version"))
            val runtime = java.io.File(app.noBackupFilesDir, "snaptok-runtime-" + BuildConfig.VERSION_CODE)
            val launcher = java.io.File(app.applicationInfo.nativeLibraryDir, "libsnaptok_python.so")
            val program = "import subprocess, os; subprocess.Popen(['/system/bin/sleep','60']); print('fixture', flush=True); os._exit(7)"
            val builder = ProcessBuilder(launcher.absolutePath, "-c", program).directory(runtime)
            builder.environment()["PYTHONHOME"] = runtime.absolutePath
            builder.environment()["LD_LIBRARY_PATH"] = java.io.File(runtime, "lib").absolutePath
            val started = System.nanoTime()
            val result = runEngineProcess(builder) { code, stdout, _ -> code to stdout.collect() }
            assertEquals(7 to "fixture\n", result)
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) < 30)
            assertFalse("Other processes keep running", stranger.waitFor(100, TimeUnit.MILLISECONDS))
        } finally { stranger.destroyForcibly() }
    }
}
