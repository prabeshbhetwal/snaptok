package app.snaptok.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeAliasesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun restoresOnlyMissingKnownAliasesWithoutOverwritingIndependentFiles() {
        val lib = temp.newFolder("lib")
        File(lib, "libsqlite3_python.so").writeText("sqlite")
        File(lib, "libsqlite3.so.0").writeText("existing")
        repeat(2) { NativeExtractor.restoreLibraryAliases(lib) }
        assertEquals("sqlite", File(lib, "libsqlite3.so").readText())
        assertEquals("existing", File(lib, "libsqlite3.so.0").readText())
        assertFalse(File(lib, "libcrypto.so").exists())
    }
}
