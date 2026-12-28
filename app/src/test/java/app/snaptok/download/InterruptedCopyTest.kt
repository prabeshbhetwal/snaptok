package app.snaptok.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InterruptedCopyTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyAPrefixOfTheNewFileCountsAsItsInterruptedCopy() {
        val content = ByteArray(200_000) { (it * 31).toByte() }
        val file = temp.newFile("video.mp4").apply { writeBytes(content) }
        for (length in listOf(0, 1, 64 * 1024, 150_000, content.size)) {
            assertTrue("$length bytes", isInterruptedCopy(content.copyOf(length).inputStream(), file))
        }
        assertFalse(isInterruptedCopy(byteArrayOf(1, 2, 3).inputStream(), file))
        assertFalse(isInterruptedCopy((content.copyOf(150_000) + 99).inputStream(), file))
        assertFalse("Longer than the new file", isInterruptedCopy((content + 1).inputStream(), file))
    }
}
